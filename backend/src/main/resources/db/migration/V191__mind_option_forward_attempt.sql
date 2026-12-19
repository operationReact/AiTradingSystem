-- Link exactly one virtual execution decision to a durable Mind opportunity.
-- Strategy identifiers must accommodate the existing experimental structures.
ALTER TABLE mind_option_paper_basket ALTER COLUMN strategy_id TYPE VARCHAR(80);
ALTER TABLE mind_fno_paper_cycle_event ALTER COLUMN strategy_id TYPE VARCHAR(80);
ALTER TABLE mind_option_roll_intent ALTER COLUMN strategy_id TYPE VARCHAR(80);
CREATE TABLE mind_option_forward_attempt (
  room_id UUID NOT NULL REFERENCES customer_paper_account(room_id),
  user_id UUID NOT NULL REFERENCES app_user(id),
  engine VARCHAR(32) NOT NULL CHECK(engine='OPTIONS_INTRADAY'),
  cycle_at TIMESTAMPTZ NOT NULL,
  symbol VARCHAR(120) NOT NULL,
  strategy VARCHAR(80) NOT NULL,
  attempted_at TIMESTAMPTZ NOT NULL,
  status VARCHAR(40) NOT NULL,
  reason VARCHAR(160) NOT NULL,
  basket_id UUID UNIQUE REFERENCES mind_option_paper_basket(id),
  PRIMARY KEY(room_id,engine,cycle_at,symbol,strategy),
  FOREIGN KEY(engine,cycle_at,symbol,strategy)
    REFERENCES mind_engine_observation(engine,cycle_at,symbol,strategy),
  CHECK ((basket_id IS NOT NULL)=(status='FILLED_PENDING_AUDIT'))
);
CREATE INDEX mind_option_forward_attempt_room_at_idx ON mind_option_forward_attempt(room_id,attempted_at DESC);
