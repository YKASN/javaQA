ALTER TABLE app_chats ADD COLUMN content_version BIGINT NOT NULL DEFAULT 0,
 ADD COLUMN detail_version BIGINT NOT NULL DEFAULT 0, ADD COLUMN next_seq INT NOT NULL DEFAULT 0,
 ADD COLUMN event_offset BIGINT NOT NULL DEFAULT 0, ADD COLUMN projected_offset BIGINT NOT NULL DEFAULT 0,
 ADD COLUMN history_mode VARCHAR(16) NOT NULL DEFAULT 'sync';
CREATE TABLE app_chat_cache_state(id INT PRIMARY KEY,catalog_version BIGINT NOT NULL);
INSERT INTO app_chat_cache_state VALUES(1,0);
CREATE TABLE app_chat_events(
 event_id VARCHAR(64) PRIMARY KEY,chat_id VARCHAR(200) NOT NULL,event_offset BIGINT NOT NULL,
 revision INT NOT NULL,event_type VARCHAR(16) NOT NULL,projection_mode VARCHAR(16) NOT NULL,
 message_id VARCHAR(256),payload LONGTEXT NOT NULL,payload_hash VARCHAR(64) NOT NULL,committed_at BIGINT NOT NULL,
 UNIQUE KEY app_chat_events_offset(chat_id,event_offset),UNIQUE KEY app_chat_event_message_unique(message_id)
);
CREATE TABLE app_chat_outbox(
 event_id VARCHAR(64) PRIMARY KEY,status VARCHAR(16) NOT NULL,attempts INT NOT NULL,next_attempt_at BIGINT NOT NULL,
 worker_token VARCHAR(64),lease_until BIGINT NOT NULL,last_error_code VARCHAR(100),
 KEY app_chat_outbox_ready(status,next_attempt_at)
);
CREATE TABLE app_chat_history_inbox(event_id VARCHAR(64) PRIMARY KEY,applied_at BIGINT NOT NULL);
CREATE TABLE app_chat_history_tombstones(chat_id VARCHAR(200) PRIMARY KEY,deletion_offset BIGINT NOT NULL,deleted_at BIGINT NOT NULL);
CREATE TABLE app_chat_history_projection(
 id VARCHAR(256) PRIMARY KEY,chat_id VARCHAR(200) NOT NULL,seq INT NOT NULL,revision INT NOT NULL,
 role VARCHAR(20) NOT NULL,parts LONGTEXT NOT NULL,created_at BIGINT NOT NULL,UNIQUE KEY app_chat_shadow_seq(chat_id,seq)
);
