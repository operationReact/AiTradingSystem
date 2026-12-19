-- Point-in-time independent research assessments, not trade orders or realized outcomes.
CREATE TABLE mind_trendlyne_assessment (
 engine varchar(32) NOT NULL,
 symbol varchar(120) NOT NULL,
 strategy varchar(80) NOT NULL,
 observation_at timestamptz NOT NULL,
 assessed_at timestamptz NOT NULL,
 effect varchar(32) NOT NULL CHECK (effect IN ('SUPPORTS','NEUTRAL','CAUTION','MISSING','CONTEXT_ONLY')),
 reason text NOT NULL CHECK (length(reason)<=2000),
 provider_as_of date,
 acquired_at timestamptz,
 PRIMARY KEY(engine,symbol,strategy,observation_at)
);
CREATE INDEX mind_trendlyne_assessment_recent_idx ON mind_trendlyne_assessment(engine,assessed_at DESC);
CREATE TABLE mind_trendlyne_category_attempt (
 category varchar(40) NOT NULL,
 subject varchar(128) NOT NULL,
 attempted_at timestamptz NOT NULL,
 state varchar(64) NOT NULL,
 acquired_at timestamptz,
 partial boolean NOT NULL,
 row_count integer NOT NULL CHECK (row_count>=0),
 PRIMARY KEY(category,subject)
);

CREATE TABLE mind_trendlyne_outcome (
 engine varchar(32) NOT NULL,
 symbol varchar(120) NOT NULL,
 strategy varchar(80) NOT NULL,
 observation_at timestamptz NOT NULL,
 session_date date NOT NULL,
 measured_at timestamptz NOT NULL,
 return_percent numeric(18,6) NOT NULL,
 PRIMARY KEY(engine,symbol,strategy,observation_at),
 FOREIGN KEY(engine,symbol,strategy,observation_at)
 REFERENCES mind_trendlyne_assessment(engine,symbol,strategy,observation_at)
);
