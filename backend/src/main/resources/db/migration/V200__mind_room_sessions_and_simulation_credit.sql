ALTER TABLE customer_trading_room ADD COLUMN mind_engine varchar(32);
ALTER TABLE customer_trading_room ADD COLUMN archived_at timestamptz;
ALTER TABLE customer_trading_room ADD CONSTRAINT ck_mind_room_engine CHECK (
 mind_engine IS NULL OR (mode='PAPER' AND mind_engine IN
 ('EQUITY_INTRADAY','EQUITY_SWING','EQUITY_POSITIONAL','OPTIONS_INTRADAY','OPTIONS_POSITIONAL','FUTURES_INTRADAY','FUTURES_POSITIONAL','MULTIBAGGER')));
CREATE UNIQUE INDEX ux_mind_room_engine ON customer_trading_room(user_id,mind_engine)
 WHERE mind_engine IS NOT NULL AND archived_at IS NULL;
-- Additional simulation capital is a separate immutable contribution, never trading P&L.
CREATE TABLE mind_paper_simulation_credit (
 id uuid PRIMARY KEY,
 room_id uuid NOT NULL REFERENCES customer_paper_account(room_id) ON DELETE RESTRICT,
 user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,
 amount_paise bigint NOT NULL CHECK(amount_paise>0),
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_mind_sim_credit_owner ON mind_paper_simulation_credit(user_id,room_id);
