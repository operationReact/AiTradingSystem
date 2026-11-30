-- Additive widening: a manual PAPER square-off is a distinct, audited lifecycle reason. It must not be
-- recorded as the scheduled INTRADAY_CUTOFF, because the audit trail and learning exports depend on the
-- reason. Existing rows are unaffected: every previously allowed value stays allowed.
ALTER TABLE paper_order DROP CONSTRAINT ck_paper_order_lifecycle_reason;
ALTER TABLE paper_order ADD CONSTRAINT ck_paper_order_lifecycle_reason CHECK (
    lifecycle_reason IS NULL OR lifecycle_reason IN (
        'CUSTOMER_ORDER', 'STRATEGY_SIGNAL', 'STOP_LOSS', 'TARGET', 'TRAILING_STOP',
        'INTRADAY_CUTOFF', 'MANUAL_SQUARE_OFF'
    )
);

ALTER TABLE paper_trade_lot_close DROP CONSTRAINT ck_paper_trade_lot_close_reason;
ALTER TABLE paper_trade_lot_close ADD CONSTRAINT ck_paper_trade_lot_close_reason CHECK (
    exit_reason IS NULL OR exit_reason IN (
        'CUSTOMER_ORDER', 'STOP_LOSS', 'TARGET', 'TRAILING_STOP', 'INTRADAY_CUTOFF', 'MANUAL_SQUARE_OFF'
    )
);
