CREATE TABLE IF NOT EXISTS app_users (
 id VARCHAR(200) PRIMARY KEY, username VARCHAR(200) NOT NULL, name VARCHAR(300) NOT NULL,
 email VARCHAR(500) NOT NULL, role VARCHAR(20) NOT NULL DEFAULT 'user', disabled BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE IF NOT EXISTS app_chats (
 id VARCHAR(200) PRIMARY KEY, owner_id VARCHAR(200) NOT NULL REFERENCES app_users(id),
 title VARCHAR(500) NOT NULL, weight_mode VARCHAR(20) NOT NULL DEFAULT 'fast', visibility VARCHAR(20) NOT NULL DEFAULT 'private',
 revision INTEGER NOT NULL DEFAULT 1, busy BOOLEAN NOT NULL DEFAULT FALSE, temporary BOOLEAN NOT NULL DEFAULT FALSE,
 parent_chat_id VARCHAR(200), parent_message_id VARCHAR(256), created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS app_chats_owner ON app_chats(owner_id,updated_at);
CREATE TABLE IF NOT EXISTS app_messages (
 id VARCHAR(256) PRIMARY KEY, chat_id VARCHAR(200) NOT NULL REFERENCES app_chats(id) ON DELETE CASCADE,
 seq INTEGER NOT NULL, revision INTEGER NOT NULL, role VARCHAR(20) NOT NULL, parts TEXT NOT NULL,
 is_favorite BOOLEAN NOT NULL DEFAULT FALSE, suggestion TEXT, created_at BIGINT NOT NULL,
 UNIQUE(chat_id,seq)
);
CREATE TABLE IF NOT EXISTS app_votes (
 chat_id VARCHAR(200) NOT NULL REFERENCES app_chats(id) ON DELETE CASCADE,
 message_id VARCHAR(256) NOT NULL REFERENCES app_messages(id) ON DELETE CASCADE,
 is_upvoted BOOLEAN NOT NULL, PRIMARY KEY(chat_id,message_id)
);
CREATE TABLE IF NOT EXISTS app_batches (
 id VARCHAR(200) PRIMARY KEY, owner_id VARCHAR(200) NOT NULL REFERENCES app_users(id), scope VARCHAR(20) NOT NULL,
 chat_id VARCHAR(200), file_count INTEGER NOT NULL DEFAULT 0, total_bytes BIGINT NOT NULL DEFAULT 0, expires_at BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS app_attachments (
 id VARCHAR(200) PRIMARY KEY, batch_id VARCHAR(200) NOT NULL REFERENCES app_batches(id), owner_id VARCHAR(200) NOT NULL REFERENCES app_users(id),
 scope VARCHAR(20) NOT NULL, chat_id VARCHAR(200), filename VARCHAR(500) NOT NULL, mime_type VARCHAR(200) NOT NULL,
 size_bytes BIGINT NOT NULL, sha256 VARCHAR(64) NOT NULL, status VARCHAR(30) NOT NULL, evidence_version INTEGER NOT NULL,
 evidence TEXT NOT NULL, error_code VARCHAR(100) NOT NULL DEFAULT '', expires_at BIGINT NOT NULL, deleted BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE IF NOT EXISTS app_revisions (
 id VARCHAR(200) PRIMARY KEY, attachment_id VARCHAR(200) NOT NULL REFERENCES app_attachments(id),
 evidence_id VARCHAR(300) NOT NULL, from_version INTEGER NOT NULL, to_version INTEGER NOT NULL,
 previous_content TEXT NOT NULL, corrected_content TEXT NOT NULL, reason VARCHAR(500) NOT NULL, created_at BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS app_document_grants (
 user_id VARCHAR(200) NOT NULL, doc_id VARCHAR(200) NOT NULL, PRIMARY KEY(user_id,doc_id)
);
CREATE TABLE IF NOT EXISTS app_space_grants (
 user_id VARCHAR(200) NOT NULL, site VARCHAR(253) NOT NULL, space_id VARCHAR(200) NOT NULL,
 can_read BOOLEAN NOT NULL, updated_at BIGINT NOT NULL, PRIMARY KEY(user_id,site,space_id)
);
CREATE TABLE IF NOT EXISTS app_document_sources (
 doc_id VARCHAR(200) PRIMARY KEY, site VARCHAR(253) NOT NULL, space_id VARCHAR(200) NOT NULL,
 active BOOLEAN NOT NULL DEFAULT FALSE, source_version VARCHAR(200) NOT NULL,
 content_hash VARCHAR(64) NOT NULL, sync_token VARCHAR(100) NOT NULL, updated_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS app_sources_space ON app_document_sources(site,space_id,active);
ALTER TABLE app_document_sources ADD COLUMN IF NOT EXISTS title VARCHAR(2000);
ALTER TABLE app_document_sources ADD COLUMN IF NOT EXISTS source_url VARCHAR(4000);
ALTER TABLE app_document_sources ADD COLUMN IF NOT EXISTS space_label VARCHAR(500);
ALTER TABLE app_document_sources ADD COLUMN IF NOT EXISTS doc_type VARCHAR(200);
ALTER TABLE app_document_sources ADD COLUMN IF NOT EXISTS last_updated VARCHAR(200);
CREATE TABLE IF NOT EXISTS app_preferences (
 user_id VARCHAR(200) PRIMARY KEY REFERENCES app_users(id), payload TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS app_sso_nonces (nonce VARCHAR(100) PRIMARY KEY, expires_at BIGINT NOT NULL);
CREATE TABLE IF NOT EXISTS app_snapshots (
 chat_id VARCHAR(200) PRIMARY KEY REFERENCES app_chats(id) ON DELETE CASCADE,
 revision INTEGER NOT NULL, version INTEGER NOT NULL, payload TEXT NOT NULL
);
