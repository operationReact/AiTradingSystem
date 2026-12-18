-- Preserve legacy rooms while storing the customer's explicit product and horizon.
ALTER TABLE customer_trading_room ADD COLUMN room_kind VARCHAR(32);
ALTER TABLE customer_trading_room ADD CONSTRAINT ck_customer_room_kind CHECK (
    room_kind IS NULL OR room_kind IN ('EQUITY_INTRADAY','EQUITY_SWING',
    'EQUITY_POSITIONAL','EQUITY_MULTIBAGGER','OPTIONS_INTRADAY',
    'OPTIONS_POSITIONAL','FUTURES_INTRADAY','FUTURES_POSITIONAL'));
