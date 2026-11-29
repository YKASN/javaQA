ALTER TABLE app_chats ADD COLUMN IF NOT EXISTS content_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE app_chats ADD COLUMN IF NOT EXISTS detail_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE app_chats ADD COLUMN IF NOT EXISTS next_seq INTEGER NOT NULL DEFAULT 0;
ALTER TABLE app_chats ADD COLUMN IF NOT EXISTS event_offset BIGINT NOT NULL DEFAULT 0;
ALTER TABLE app_chats ADD COLUMN IF NOT EXISTS projected_offset BIGINT NOT NULL DEFAULT 0;
ALTER TABLE app_chats ADD COLUMN IF NOT EXISTS history_mode VARCHAR(16) NOT NULL DEFAULT 'sync';
CREATE TABLE IF NOT EXISTS app_chat_cache_state(id INTEGER PRIMARY KEY,catalog_version BIGINT NOT NULL);
INSERT INTO app_chat_cache_state(id,catalog_version) SELECT 1,0 WHERE NOT EXISTS(SELECT 1 FROM app_chat_cache_state WHERE id=1);
CREATE TABLE IF NOT EXISTS app_chat_events(
 event_id VARCHAR(64) PRIMARY KEY, chat_id VARCHAR(200) NOT NULL, event_offset BIGINT NOT NULL,
 revision INTEGER NOT NULL, event_type VARCHAR(16) NOT NULL, projection_mode VARCHAR(16) NOT NULL,
 message_id VARCHAR(256), payload TEXT NOT NULL, payload_hash VARCHAR(64) NOT NULL, committed_at BIGINT NOT NULL,
 UNIQUE(chat_id,event_offset)
);
CREATE INDEX IF NOT EXISTS app_chat_event_message ON app_chat_events(message_id);
CREATE UNIQUE INDEX IF NOT EXISTS app_chat_event_message_unique ON app_chat_events(message_id);
ALTER TABLE app_chat_events ADD COLUMN IF NOT EXISTS projected BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX IF NOT EXISTS app_chat_event_pending ON app_chat_events(projected,committed_at);
CREATE TABLE IF NOT EXISTS app_chat_outbox(
 event_id VARCHAR(64) PRIMARY KEY, status VARCHAR(16) NOT NULL, attempts INTEGER NOT NULL,
 next_attempt_at BIGINT NOT NULL, worker_token VARCHAR(64), lease_until BIGINT NOT NULL,
 last_error_code VARCHAR(100)
);
CREATE INDEX IF NOT EXISTS app_chat_outbox_ready ON app_chat_outbox(status,next_attempt_at);
CREATE TABLE IF NOT EXISTS app_chat_history_inbox(event_id VARCHAR(64) PRIMARY KEY,applied_at BIGINT NOT NULL);
UPDATE app_chat_events SET projected=TRUE WHERE projected=FALSE AND EXISTS(SELECT 1 FROM app_chat_history_inbox i WHERE i.event_id=app_chat_events.event_id);
CREATE TABLE IF NOT EXISTS app_chat_history_tombstones(chat_id VARCHAR(200) PRIMARY KEY,deletion_offset BIGINT NOT NULL,deleted_at BIGINT NOT NULL);
CREATE TABLE IF NOT EXISTS app_chat_history_projection(
 id VARCHAR(256) PRIMARY KEY,chat_id VARCHAR(200) NOT NULL,seq INTEGER NOT NULL,revision INTEGER NOT NULL,
 role VARCHAR(20) NOT NULL,parts TEXT NOT NULL,created_at BIGINT NOT NULL,UNIQUE(chat_id,seq)
);
