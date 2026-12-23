-- Lowest and highest tradable prices seen (sampled about every two seconds) since the previous minute's
-- save, so a replay can tell when a stop or target was touched between two saved prices.
ALTER TABLE mind_option_price_minute
    ADD COLUMN bid_low_paise INTEGER CHECK (bid_low_paise > 0),
    ADD COLUMN bid_high_paise INTEGER,
    ADD COLUMN ask_low_paise INTEGER CHECK (ask_low_paise > 0),
    ADD COLUMN ask_high_paise INTEGER,
    ADD CONSTRAINT mind_option_price_minute_range CHECK (
        (bid_low_paise IS NULL AND bid_high_paise IS NULL AND ask_low_paise IS NULL AND ask_high_paise IS NULL)
        OR (bid_low_paise <= bid_high_paise AND ask_low_paise <= ask_high_paise
            AND bid_high_paise IS NOT NULL AND ask_high_paise IS NOT NULL
            AND bid_low_paise IS NOT NULL AND ask_low_paise IS NOT NULL));
