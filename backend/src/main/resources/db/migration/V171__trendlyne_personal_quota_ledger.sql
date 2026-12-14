-- Personal research quota metadata only. No credentials or provider data.
CREATE TABLE trendlyne_personal_quota_guard (
    id INTEGER PRIMARY KEY CHECK (id = 1)
);
INSERT INTO trendlyne_personal_quota_guard (id) VALUES (1);

CREATE TABLE trendlyne_personal_quota_reservation (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    reserved_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX trendlyne_personal_quota_reservation_at_idx
    ON trendlyne_personal_quota_reservation (reserved_at);
