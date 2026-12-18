-- Operator-attested market and corporate events (each with an https source); never inferred.
CREATE TABLE mind_option_event (
    id UUID PRIMARY KEY,
    underlying_key VARCHAR(96),
    event_date DATE NOT NULL,
    starts_at TIMESTAMPTZ,
    kind VARCHAR(32) NOT NULL CHECK (kind IN ('RBI_POLICY','UNION_BUDGET','FOMC','CPI_INDIA','GDP_INDIA','EARNINGS',
        'DIVIDEND','CORPORATE_ACTION','ELECTION_RESULT','INDEX_REBALANCE','OTHER')),
    title VARCHAR(160) NOT NULL,
    source_url VARCHAR(400) NOT NULL CHECK (source_url ~ '^https://[A-Za-z0-9.-]+(/.*)?$'),
    attested_by VARCHAR(200) NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    CHECK (underlying_key IS NULL OR underlying_key ~ '^(NSE_INDEX|BSE_INDEX)\|[A-Za-z0-9 ._-]{1,80}$|^NSE_EQ\|[A-Z0-9]{12}$')
);
CREATE UNIQUE INDEX ix_mind_option_event_identity ON mind_option_event(kind, event_date, COALESCE(underlying_key,'MARKET'));
CREATE INDEX ix_mind_option_event_date ON mind_option_event(event_date);

-- Persisted ATM IV observations (at most one per minute per underlying) for IV expansion/contraction.
CREATE TABLE mind_option_iv_observation (
    underlying_key VARCHAR(96) NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL,
    expiry DATE NOT NULL,
    atm_iv NUMERIC(10,4) NOT NULL CHECK (atm_iv > 0 AND atm_iv <= 500),
    PRIMARY KEY (underlying_key, observed_at)
);

-- Expiry roll: a SWING basket closed on its expiry day may be re-opened once on the next listed expiry.
ALTER TABLE mind_option_paper_basket ADD COLUMN rolled_from UUID REFERENCES mind_option_paper_basket(id);
CREATE TABLE mind_option_roll_intent (
    id UUID PRIMARY KEY,
    room_id UUID NOT NULL,
    user_id UUID NOT NULL REFERENCES app_user(id),
    from_basket UUID NOT NULL UNIQUE REFERENCES mind_option_paper_basket(id),
    underlying_key VARCHAR(96) NOT NULL,
    strategy_id VARCHAR(30) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at),
    consumed_basket UUID REFERENCES mind_option_paper_basket(id),
    consumed_at TIMESTAMPTZ,
    CHECK ((consumed_basket IS NULL) = (consumed_at IS NULL))
);
CREATE INDEX ix_mind_option_roll_intent_pending ON mind_option_roll_intent(room_id, user_id) WHERE consumed_at IS NULL;

-- Quantity beyond displayed top-of-book depth on a quote close, priced by the conservative depth model.
ALTER TABLE mind_option_paper_basket_leg ADD COLUMN exit_depth_shortfall INTEGER CHECK (exit_depth_shortfall >= 0);
