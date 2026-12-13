-- Official NSE CMTR/59722 and CMTR/65587. Oct 21 2025 is a special Muhurat session,
-- excluded only from the regular-session private research cohort in Java.
INSERT INTO market_holiday(trade_date,market,holiday_name,source,source_as_of) VALUES
 ('2024-12-25','NSE_CASH','Christmas','NSE_CMTR_59722','2023-12-12'),
 ('2025-02-26','NSE_CASH','Mahashivratri','NSE_CMTR_65587','2024-12-13'),
 ('2025-03-14','NSE_CASH','Holi','NSE_CMTR_65587','2024-12-13'),
 ('2025-03-31','NSE_CASH','Id-Ul-Fitr','NSE_CMTR_65587','2024-12-13'),
 ('2025-04-10','NSE_CASH','Mahavir Jayanti','NSE_CMTR_65587','2024-12-13'),
 ('2025-04-14','NSE_CASH','Ambedkar Jayanti','NSE_CMTR_65587','2024-12-13'),
 ('2025-04-18','NSE_CASH','Good Friday','NSE_CMTR_65587','2024-12-13'),
 ('2025-05-01','NSE_CASH','Maharashtra Day','NSE_CMTR_65587','2024-12-13'),
 ('2025-08-15','NSE_CASH','Independence Day','NSE_CMTR_65587','2024-12-13'),
 ('2025-08-27','NSE_CASH','Ganesh Chaturthi','NSE_CMTR_65587','2024-12-13'),
 ('2025-10-02','NSE_CASH','Gandhi Jayanti and Dussehra','NSE_CMTR_65587','2024-12-13'),
 ('2025-10-22','NSE_CASH','Diwali Balipratipada','NSE_CMTR_65587','2024-12-13'),
 ('2025-11-05','NSE_CASH','Guru Nanak Jayanti','NSE_CMTR_65587','2024-12-13'),
 ('2025-12-25','NSE_CASH','Christmas','NSE_CMTR_65587','2024-12-13')
ON CONFLICT(trade_date) DO NOTHING;

-- Positive historical exchange eligibility evidence only. A current roster or
-- a truncated provider response is not proof of historical CAS eligibility.
CREATE TABLE mind_history_cas_attestation (
 isin VARCHAR(12) NOT NULL,
 session_date DATE NOT NULL CHECK(session_date >= DATE '2026-08-03' AND session_date < DATE '2026-12-07'),
 source_reference VARCHAR(500) NOT NULL,
 source_sha256 VARCHAR(64) NOT NULL CHECK(source_sha256 ~ '^[0-9a-f]{64}$'),
 verified_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 PRIMARY KEY(isin,session_date)
);
CREATE TABLE mind_history_ingestion_gap (
 run_id UUID NOT NULL REFERENCES mind_history_ingestion_run(id),
 instrument_id BIGINT NOT NULL,
 session_date DATE NOT NULL,
 expected_bars INTEGER NOT NULL,
 observed_bars INTEGER NOT NULL,
 reason VARCHAR(80) NOT NULL,
 updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 PRIMARY KEY(run_id,instrument_id,session_date)
);
-- Reconcile existing pre-CAS gaps and recent windows containing validated sessions.
-- Preserve all candle/attempt data. Do not repeatedly download unverified CAS windows.
UPDATE mind_history_ingestion_window SET state='RETRY',attempts=0,available_at=now(),updated_at=now()
WHERE state='INCOMPLETE' AND (date_from<DATE '2026-08-01' OR stored_sessions>0);
