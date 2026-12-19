-- Customer-private inbox and asynchronous push queue. No order side effects.
CREATE TABLE customer_notification_epoch (
 singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
 started_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO customer_notification_epoch DEFAULT VALUES;
CREATE TABLE customer_notification_setting (
 user_id uuid PRIMARY KEY REFERENCES app_user(id) ON DELETE CASCADE,
 push_enabled boolean NOT NULL DEFAULT false,
 detail_enabled boolean NOT NULL DEFAULT false,
 engines text[] NOT NULL DEFAULT ARRAY['EQUITY_INTRADAY','EQUITY_SWING','EQUITY_POSITIONAL','OPTIONS_INTRADAY','OPTIONS_POSITIONAL','FUTURES_INTRADAY','FUTURES_POSITIONAL','MULTIBAGGER','SYSTEM'],
 kinds text[] NOT NULL DEFAULT ARRAY['ENTRY','ADJUST','EXIT','SYSTEM','DAILY'],
 updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE customer_notification (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 dedupe_key text NOT NULL,
 engine varchar(32) NOT NULL,
 kind varchar(24) NOT NULL,
 title varchar(160) NOT NULL,
 message text NOT NULL,
 occurred_at timestamptz NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 read_at timestamptz,
 room_id uuid,
 entity_id text,
 symbol text,
 strategy text,
 source_at timestamptz,
 UNIQUE(user_id,dedupe_key)
);
CREATE INDEX customer_notification_inbox_idx ON customer_notification(user_id,occurred_at DESC,id DESC);
CREATE INDEX customer_notification_unread_idx ON customer_notification(user_id) WHERE read_at IS NULL;
CREATE INDEX customer_notification_created_idx ON customer_notification(created_at);
CREATE TABLE customer_push_device (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 token text NOT NULL UNIQUE CHECK(length(token) BETWEEN 20 AND 4096),
 platform varchar(12) NOT NULL CHECK(platform IN ('ANDROID','IOS','WEB')),
 registered_at timestamptz NOT NULL DEFAULT now(),
 refreshed_at timestamptz NOT NULL DEFAULT now(),
 revoked_at timestamptz
);
CREATE INDEX customer_push_device_owner_idx ON customer_push_device(user_id) WHERE revoked_at IS NULL;
CREATE TABLE customer_push_delivery (
 notification_id uuid NOT NULL REFERENCES customer_notification(id) ON DELETE CASCADE,
 device_id uuid NOT NULL REFERENCES customer_push_device(id) ON DELETE CASCADE,
 status varchar(20) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','SENDING','SENT','FAILED','SUPPRESSED')),
 attempts integer NOT NULL DEFAULT 0,
 next_try_at timestamptz NOT NULL DEFAULT now(),
 lease uuid,
 lease_until timestamptz,
 last_code varchar(48),
 PRIMARY KEY(notification_id,device_id)
);
CREATE INDEX customer_push_delivery_due_idx ON customer_push_delivery(next_try_at) WHERE status IN ('PENDING','SENDING');
CREATE INDEX mind_fno_notification_cycle_idx ON mind_fno_paper_cycle_event(created_at)
 WHERE action IN ('ENTER','EXIT','ADJUST') OR status IN ('UNKNOWN','FILLED_AUDIT_MISMATCH','FILLED_AUDIT_UNKNOWN');
CREATE INDEX mind_equity_notification_entry_idx ON mind_equity_forward_paper(entry_at);
CREATE INDEX mind_equity_notification_exit_idx ON mind_equity_forward_paper(exit_at) WHERE exit_at IS NOT NULL;
CREATE INDEX mind_position_notification_idx ON mind_option_position_event(evaluated_at);
CREATE INDEX mind_fno_notification_exit_idx ON mind_fno_paper_cycle_event(evaluated_at) WHERE action='EXIT' AND status='FILLED_RECONCILED';
CREATE INDEX mind_live_paper_notification_entry_idx ON mind_live_paper_trade(entry_at);
CREATE INDEX mind_live_paper_notification_exit_idx ON mind_live_paper_trade(exit_at) WHERE exit_at IS NOT NULL;
