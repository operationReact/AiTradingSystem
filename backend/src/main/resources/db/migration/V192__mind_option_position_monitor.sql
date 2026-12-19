-- Pause entries independently of the emergency worker stop.
ALTER TABLE mind_fno_paper_automation ADD COLUMN entries_paused boolean NOT NULL DEFAULT false;
-- Latest per-basket monitoring state survives restart; transition history is append-only.
ALTER TABLE mind_option_paper_basket ADD COLUMN monitor_checked_at timestamptz,
 ADD COLUMN monitor_status varchar(40), ADD COLUMN monitor_reason varchar(100);
CREATE TABLE mind_option_position_event (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 basket_id uuid NOT NULL REFERENCES mind_option_paper_basket(id),
 evaluated_at timestamptz NOT NULL,
 status varchar(40) NOT NULL,
 reason varchar(100) NOT NULL
);
CREATE INDEX mind_option_position_event_basket_idx ON mind_option_position_event(basket_id,id DESC);
