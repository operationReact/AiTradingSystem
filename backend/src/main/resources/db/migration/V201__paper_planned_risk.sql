-- PAPER trades are sized per room rule (no wallet). Record the risk planned at entry so
-- each closed trade can be measured in R (net P&L / planned risk).
ALTER TABLE mind_live_paper_trade ADD COLUMN planned_risk_paise bigint CHECK (planned_risk_paise IS NULL OR planned_risk_paise > 0);
ALTER TABLE mind_live_paper_trade ADD COLUMN sizing_rule varchar(64);
ALTER TABLE mind_option_paper_basket ADD COLUMN planned_max_loss_paise bigint CHECK (planned_max_loss_paise IS NULL OR planned_max_loss_paise > 0);
