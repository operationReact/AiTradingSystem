-- Owner-scoped observations, not official end-of-day prices or return history.
-- Distinguish PAPER marked balances and each connected LIVE broker's holdings.
CREATE TABLE customer_portfolio_observation (
    user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    scope VARCHAR(12) NOT NULL CHECK (scope IN ('PAPER','ANGEL_ONE','UPSTOX')),
    observation_date DATE NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL,
    value_inr NUMERIC(24,2) NOT NULL CHECK (value_inr >= 0),
    PRIMARY KEY (user_id, scope, observation_date)
);
