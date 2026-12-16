-- Distinguish a released hold from one atomically used for an actual PAPER fill.
ALTER TABLE mind_paper_cash_reservation
    DROP CONSTRAINT mind_paper_cash_reservation_release_reason_check,
    ADD COLUMN consumed_order_id UUID UNIQUE REFERENCES customer_paper_manual_order(id) ON DELETE RESTRICT,
    ADD CONSTRAINT mind_paper_reservation_release_reason
      CHECK (release_reason IN ('RELEASED','EXPIRED','CONSUMED')),
    ADD CONSTRAINT mind_paper_reservation_consumed_receipt
      CHECK ((consumed_order_id IS NULL AND release_reason IS DISTINCT FROM 'CONSUMED')
          OR (consumed_order_id IS NOT NULL AND release_reason IS NOT DISTINCT FROM 'CONSUMED'));
