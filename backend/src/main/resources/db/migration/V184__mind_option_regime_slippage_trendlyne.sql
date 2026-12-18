-- Entry regime, Trendlyne effect and half-spread execution cost for strategy analytics.
ALTER TABLE mind_option_paper_basket
    ADD COLUMN entry_regime VARCHAR(24),
    ADD COLUMN trendlyne_effect VARCHAR(16) CHECK (trendlyne_effect IN ('NOT_APPLICABLE','MISSING','SUPPORTS','NEUTRAL','CAUTION'));
ALTER TABLE mind_option_paper_basket_leg
    ADD COLUMN entry_half_spread_paise BIGINT CHECK (entry_half_spread_paise >= 0),
    ADD COLUMN exit_half_spread_paise BIGINT CHECK (exit_half_spread_paise >= 0);
