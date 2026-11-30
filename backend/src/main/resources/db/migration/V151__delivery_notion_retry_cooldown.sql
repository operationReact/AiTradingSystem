-- A Notion rate limit applies to the integration, not just the last ticket.
-- Keep the cooldown durable so a worker restart cannot reset Retry-After.
CREATE TABLE trading_delivery_notion_control (
    id INT PRIMARY KEY CHECK(id=1),
    retry_after TIMESTAMPTZ NOT NULL
);
INSERT INTO trading_delivery_notion_control VALUES(1,'1970-01-01T00:00:00Z');
