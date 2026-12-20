-- PAPER-only inventory custody. An option reservation cannot manufacture shares or debit real money.
CREATE TABLE mind_option_equity_reservation (
    basket_id UUID PRIMARY KEY REFERENCES mind_option_paper_basket(id),
    user_id UUID NOT NULL REFERENCES app_user(id),
    equity_room_id UUID NOT NULL REFERENCES customer_trading_room(id),
    instrument_id BIGINT NOT NULL,
    underlying_key VARCHAR(96) NOT NULL CHECK(underlying_key ~ '^NSE_EQ\|[A-Z0-9]{12}$'),
    shares INTEGER NOT NULL CHECK(shares BETWEEN 1 AND 10000),
    entry_equity_mark NUMERIC(18,4) NOT NULL CHECK(entry_equity_mark>0),
    entry_mark_at TIMESTAMPTZ NOT NULL,
    reserved_at TIMESTAMPTZ NOT NULL,
    released_at TIMESTAMPTZ,
    exit_equity_mark NUMERIC(18,4) CHECK(exit_equity_mark>0),
    exit_mark_at TIMESTAMPTZ,
    combined_pnl_paise BIGINT,
    CHECK(entry_mark_at<=reserved_at),
    CHECK(released_at IS NULL OR released_at>=reserved_at),
    CHECK((exit_equity_mark IS NULL)=(exit_mark_at IS NULL)),
    CHECK((exit_equity_mark IS NULL)=(combined_pnl_paise IS NULL)),
    CHECK(exit_mark_at IS NULL OR exit_mark_at<=released_at),
    CHECK(released_at IS NOT NULL OR exit_equity_mark IS NULL)
);
CREATE INDEX ix_mind_option_equity_reservation_open ON mind_option_equity_reservation(equity_room_id,instrument_id) WHERE released_at IS NULL;

-- Serialize all reservations and share reductions against the same existing position row.
CREATE FUNCTION mind_option_reserve_equity_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE available INTEGER; used BIGINT;
BEGIN
    SELECT p.quantity INTO available FROM customer_paper_manual_position p
        JOIN customer_trading_room r ON r.id=p.room_id AND r.user_id=p.user_id
        JOIN mind_option_paper_basket b ON b.id=NEW.basket_id AND b.user_id=p.user_id
        JOIN customer_trading_room f ON f.id=b.room_id AND f.user_id=b.user_id
        WHERE p.room_id=NEW.equity_room_id AND p.instrument_id=NEW.instrument_id AND p.user_id=NEW.user_id
          AND r.mode='PAPER' AND r.status='PAPER_FUNDED' AND r.market_scope='EQUITY'
          AND r.focus IN ('SWING','LONG_TERM') AND r.name NOT LIKE 'Mind Auto%'
          AND f.mode='PAPER' AND f.market_scope='FNO' AND f.focus='SWING'
          AND b.strategy_id IN ('strategy.STR-187','strategy.STR-188','strategy.STR-189')
          AND b.underlying_key=NEW.underlying_key AND b.closed_at IS NULL
        FOR UPDATE OF p;
    SELECT COALESCE(SUM(shares),0) INTO used FROM mind_option_equity_reservation
        WHERE equity_room_id=NEW.equity_room_id AND instrument_id=NEW.instrument_id AND released_at IS NULL;
    IF available IS NULL OR available-used<NEW.shares THEN
        RAISE EXCEPTION 'OWNED_EQUITY_INVENTORY_UNAVAILABLE' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER mind_option_reserve_equity_guard BEFORE INSERT ON mind_option_equity_reservation
    FOR EACH ROW EXECUTE FUNCTION mind_option_reserve_equity_guard();

CREATE FUNCTION mind_option_preserve_equity_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE used BIGINT;
BEGIN
    SELECT COALESCE(SUM(shares),0) INTO used FROM mind_option_equity_reservation
        WHERE equity_room_id=OLD.room_id AND instrument_id=OLD.instrument_id AND released_at IS NULL;
    IF used>0 THEN
        IF TG_OP='DELETE' THEN RAISE EXCEPTION 'PAPER_SHARES_RESERVED_FOR_OPTIONS' USING ERRCODE='23514'; END IF;
        IF NEW.quantity<used OR NEW.user_id<>OLD.user_id OR NEW.room_id<>OLD.room_id OR NEW.instrument_id<>OLD.instrument_id THEN
            RAISE EXCEPTION 'PAPER_SHARES_RESERVED_FOR_OPTIONS' USING ERRCODE='23514';
        END IF;
    END IF;
    IF TG_OP='DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER mind_option_preserve_equity_guard BEFORE UPDATE OR DELETE ON customer_paper_manual_position
    FOR EACH ROW EXECUTE FUNCTION mind_option_preserve_equity_guard();

CREATE FUNCTION mind_option_equity_release_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.released_at IS NOT NULL OR NEW.released_at IS NULL
        OR (NEW.basket_id,NEW.user_id,NEW.equity_room_id,NEW.instrument_id,NEW.underlying_key,NEW.shares,NEW.entry_equity_mark,NEW.entry_mark_at,NEW.reserved_at)
            IS DISTINCT FROM (OLD.basket_id,OLD.user_id,OLD.equity_room_id,OLD.instrument_id,OLD.underlying_key,OLD.shares,OLD.entry_equity_mark,OLD.entry_mark_at,OLD.reserved_at)
        OR NOT EXISTS(SELECT 1 FROM mind_option_paper_basket WHERE id=OLD.basket_id AND closed_at IS NOT NULL)
    THEN RAISE EXCEPTION 'OWNED_EQUITY_IMMUTABLE_OR_OPEN' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER mind_option_equity_release_guard BEFORE UPDATE ON mind_option_equity_reservation
    FOR EACH ROW EXECUTE FUNCTION mind_option_equity_release_guard();
CREATE FUNCTION mind_option_equity_no_delete() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'OWNED_EQUITY_RESERVATION_AUDIT_IMMUTABLE' USING ERRCODE='23514'; END $$;
CREATE TRIGGER mind_option_equity_no_delete BEFORE DELETE ON mind_option_equity_reservation
    FOR EACH ROW EXECUTE FUNCTION mind_option_equity_no_delete();

-- Separate prospective event record, independent of retrospective evidence.
CREATE TABLE mind_option_event_trade (
    basket_id UUID PRIMARY KEY REFERENCES mind_option_paper_basket(id),
    room_id UUID NOT NULL REFERENCES customer_trading_room(id),
    event_id UUID NOT NULL,
    event_date DATE NOT NULL,
    event_starts_at TIMESTAMPTZ NOT NULL,
    source_url VARCHAR(400) NOT NULL,
    entry_iv_rank NUMERIC(10,4) NOT NULL CHECK(entry_iv_rank BETWEEN 70 AND 100),
    entry_iv NUMERIC(10,4) NOT NULL CHECK(entry_iv>0),
    entry_iv_at TIMESTAMPTZ NOT NULL CHECK(entry_iv_at<event_starts_at),
    UNIQUE(room_id,event_id)
);
