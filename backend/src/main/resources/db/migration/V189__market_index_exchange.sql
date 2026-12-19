-- Angel One SmartAPI official index reference, BSE independently identity-checked.
ALTER TABLE market_index_definition ADD COLUMN exchange VARCHAR(8) NOT NULL DEFAULT 'NSE'
  CHECK (exchange IN ('NSE','BSE'));
INSERT INTO market_index_definition(index_code,display_name,symbol_token,sort_order,exchange)
VALUES ('SENSEX','Sensex','99919000',7,'BSE');
