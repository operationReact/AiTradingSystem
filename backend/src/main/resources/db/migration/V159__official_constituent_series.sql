-- Preserve official constituent series without changing equity trading eligibility.
ALTER TABLE market_universe_member DROP CONSTRAINT market_universe_member_trading_symbol_check;
ALTER TABLE market_universe_member ADD CONSTRAINT market_universe_member_trading_symbol_check
    CHECK (trading_symbol ~ '^[A-Z0-9&._-]{1,50}-(EQ|BE|RR)$');
