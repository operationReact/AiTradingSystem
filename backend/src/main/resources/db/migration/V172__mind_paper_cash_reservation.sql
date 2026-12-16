-- Durable PAPER-only cash holds, sharing the existing owner-scoped wallet.
-- No automatic order dispatch or real-money balance. A released/expired hold
-- remains an immutable idempotency receipt; cash is returned exactly once.
CREATE TABLE mind_paper_cash_reservation (
    room_id UUID NOT NULL REFERENCES customer_paper_account(room_id) ON DELETE RESTRICT,
    user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
    request_id UUID NOT NULL,
    instrument_id BIGINT NOT NULL CHECK (instrument_id>0),
    amount_paise BIGINT NOT NULL CHECK (amount_paise>0),
    source_ledger_version BIGINT NOT NULL CHECK (source_ledger_version>0),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at>created_at AND expires_at<=created_at+INTERVAL '5 minutes'),
    released_at TIMESTAMPTZ,
    release_reason VARCHAR(8) CHECK (release_reason IN ('RELEASED','EXPIRED')),
    PRIMARY KEY (room_id,request_id),
    CHECK ((released_at IS NULL AND release_reason IS NULL)
        OR (released_at IS NOT NULL AND release_reason IS NOT NULL AND released_at>=created_at))
);
CREATE UNIQUE INDEX mind_paper_reservation_one_instrument
    ON mind_paper_cash_reservation(room_id,instrument_id) WHERE released_at IS NULL;
CREATE INDEX mind_paper_reservation_owner
    ON mind_paper_cash_reservation(user_id,room_id,expires_at) WHERE released_at IS NULL;
