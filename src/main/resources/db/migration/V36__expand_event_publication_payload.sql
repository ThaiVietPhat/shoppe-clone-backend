-- Catalog snapshots are now registered durably in their publishing transaction.
-- Descriptions, attributes and variants can exceed the original 4000-character limit.
ALTER TABLE event_publication ALTER COLUMN serialized_event TYPE text;
