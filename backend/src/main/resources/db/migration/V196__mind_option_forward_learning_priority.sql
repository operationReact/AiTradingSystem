-- Frozen per-entry paper-only priority adjustment; never changes risk or exit thresholds.
ALTER TABLE mind_option_paper_basket ADD COLUMN learning_priority_adjustment INTEGER
    CHECK (learning_priority_adjustment BETWEEN -10 AND 10);
