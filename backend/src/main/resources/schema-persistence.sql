CREATE TABLE IF NOT EXISTS app_persistence_state (id INTEGER PRIMARY KEY, revision BIGINT NOT NULL);
INSERT INTO app_persistence_state(id,revision) SELECT 1,0 WHERE NOT EXISTS(SELECT 1 FROM app_persistence_state WHERE id=1);
CREATE TABLE IF NOT EXISTS app_kb_documents (
 doc_id VARCHAR(128) PRIMARY KEY, payload TEXT NOT NULL, content_hash VARCHAR(64) NOT NULL,
 revision BIGINT NOT NULL, active BOOLEAN NOT NULL, updated_at BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS app_kb_chunks (
 doc_id VARCHAR(128) NOT NULL, chunk_id VARCHAR(256) NOT NULL, chunk_index INTEGER NOT NULL,
 payload TEXT NOT NULL, index_text TEXT NOT NULL, PRIMARY KEY(doc_id,chunk_id),
 FOREIGN KEY(doc_id) REFERENCES app_kb_documents(doc_id)
);
CREATE TABLE IF NOT EXISTS app_attachment_blobs (
 attachment_id VARCHAR(200) PRIMARY KEY, content BLOB NOT NULL, content_hash VARCHAR(64) NOT NULL,
 FOREIGN KEY(attachment_id) REFERENCES app_attachments(id)
);
CREATE TABLE IF NOT EXISTS app_persistence_objects (
 namespace VARCHAR(64) NOT NULL, object_key VARCHAR(200) NOT NULL, payload TEXT NOT NULL,
 content_hash VARCHAR(64) NOT NULL, revision BIGINT NOT NULL, PRIMARY KEY(namespace,object_key)
);
CREATE TABLE IF NOT EXISTS app_persistence_blobs (
 object_key VARCHAR(200) PRIMARY KEY, content BLOB NOT NULL, content_hash VARCHAR(64) NOT NULL,
 size_bytes BIGINT NOT NULL, metadata TEXT NOT NULL
);
