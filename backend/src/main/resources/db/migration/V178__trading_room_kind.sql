-- Preserve legacy rooms while storing the customer's explicit product and horizon.
ALTER TABLE customer_trading_room ADD COLUMN room_kind VARCHAR(32);
ALTER TABLE customer_trading_room ADD CONSTRAINT ck_customer_room_kind CHECK (
    room_kind IS NULL OR room_kind IN ('EQUITY_INTRADAY','EQUITY_SWING',
    'EQUITY_POSITIONAL','EQUITY_MULTIBAGGER','OPTIONS_INTRADAY',
    'OPTIONS_POSITIONAL','FUTURES_INTRADAY','FUTURES_POSITIONAL'));
ALTER TABLE customer_trading_room ADD CONSTRAINT ck_customer_room_kind_scope CHECK (
    room_kind IS NULL OR
    (room_kind='EQUITY_INTRADAY' AND market_scope='EQUITY' AND focus='INTRADAY') OR
    (room_kind IN ('EQUITY_SWING','EQUITY_POSITIONAL') AND market_scope='EQUITY' AND focus='SWING') OR
    (room_kind='EQUITY_MULTIBAGGER' AND market_scope='EQUITY' AND focus='LONG_TERM') OR
    (room_kind IN ('OPTIONS_INTRADAY','FUTURES_INTRADAY') AND market_scope='FNO' AND focus='INTRADAY') OR
    (room_kind IN ('OPTIONS_POSITIONAL','FUTURES_POSITIONAL') AND market_scope='FNO' AND focus='SWING'));
