-- Original producer revision is distinct from the observing release's revision.
ALTER TABLE trading_delivery_source_provenance ADD COLUMN source_revision VARCHAR(40)
    CHECK (source_revision IS NULL OR source_revision ~ '^[0-9a-f]{40}$');
