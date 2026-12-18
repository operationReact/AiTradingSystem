-- PAPER position adjustments (delta hedge, short-strike roll, gamma scalp) on open option baskets.
-- Each adjustment is an immutable receipt; the basket keeps running totals the wallet audit re-derives.
CREATE TABLE mind_option_paper_basket_adjustment (
    id UUID PRIMARY KEY,
    basket_id UUID NOT NULL REFERENCES mind_option_paper_basket(id),
    kind VARCHAR(24) NOT NULL CHECK (kind IN ('DELTA_HEDGE','ROLL_SHORT_STRIKE','GAMMA_SCALP')),
    reason VARCHAR(80) NOT NULL,
    decided_at TIMESTAMPTZ NOT NULL,
    net_delta_before NUMERIC(20,6) NOT NULL,
    net_delta_after NUMERIC(20,6) NOT NULL,
    flow_paise BIGINT NOT NULL,
    fees_paise BIGINT NOT NULL CHECK (fees_paise >= 0),
    brokerage_paise BIGINT NOT NULL CHECK (brokerage_paise >= 0),
    stt_paise BIGINT NOT NULL CHECK (stt_paise >= 0),
    exchange_paise BIGINT NOT NULL CHECK (exchange_paise >= 0),
    sebi_paise BIGINT NOT NULL CHECK (sebi_paise >= 0),
    stamp_paise BIGINT NOT NULL CHECK (stamp_paise >= 0),
    gst_paise BIGINT NOT NULL CHECK (gst_paise >= 0),
    CHECK (fees_paise = brokerage_paise + stt_paise + exchange_paise + sebi_paise + stamp_paise + gst_paise),
    charge_schedule VARCHAR(40) NOT NULL,
    locked_before_paise BIGINT NOT NULL CHECK (locked_before_paise > 0),
    locked_after_paise BIGINT NOT NULL CHECK (locked_after_paise >= locked_before_paise)
);
CREATE INDEX ix_mind_option_basket_adjustment_basket ON mind_option_paper_basket_adjustment(basket_id, decided_at);

ALTER TABLE mind_option_paper_basket
    ADD COLUMN adjustment_flow_paise BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN adjustment_fees_paise BIGINT NOT NULL DEFAULT 0 CHECK (adjustment_fees_paise >= 0),
    ADD COLUMN adjustment_count INTEGER NOT NULL DEFAULT 0 CHECK (adjustment_count BETWEEN 0 AND 3);

ALTER TABLE mind_option_paper_basket_leg
    ADD COLUMN opened_by_adjustment UUID REFERENCES mind_option_paper_basket_adjustment(id),
    ADD COLUMN closed_by_adjustment UUID REFERENCES mind_option_paper_basket_adjustment(id),
    ADD CONSTRAINT ck_mind_option_leg_adjustment_close CHECK (closed_by_adjustment IS NULL OR (exit_price IS NOT NULL AND exit_exchange_at IS NOT NULL));

ALTER TABLE mind_fno_paper_cycle_event DROP CONSTRAINT ck_mind_fno_paper_cycle_event_virtual;
ALTER TABLE mind_fno_paper_cycle_event ADD CONSTRAINT ck_mind_fno_paper_cycle_event_virtual
    CHECK (action IN ('NONE', 'ENTER', 'EXIT', 'ADJUST'));
