-- Historical definitions only; not loaded by Flyway and never activated by this migration.
CREATE TABLE IF NOT EXISTS attachments (
          id TEXT PRIMARY KEY, filename TEXT NOT NULL, mime_type TEXT NOT NULL,
          extension TEXT NOT NULL, size_bytes INTEGER NOT NULL, sha256 TEXT NOT NULL,
          owner_id TEXT NOT NULL, dedupe_domain TEXT NOT NULL, scope TEXT NOT NULL,
          status TEXT NOT NULL, vision_status TEXT NOT NULL DEFAULT 'not_requested',
          blob_path TEXT NOT NULL, key_id TEXT NOT NULL, created_at INTEGER NOT NULL,
          updated_at INTEGER NOT NULL, expires_at INTEGER, error_code TEXT NOT NULL DEFAULT '',
          evidence_version INTEGER NOT NULL DEFAULT 1, deleted_at INTEGER,
          knowledge_base_id TEXT, document_id TEXT, version_id TEXT,
          source_scope TEXT, active INTEGER NOT NULL DEFAULT 0,
          version_number INTEGER NOT NULL DEFAULT 0, vector_ref TEXT
        );
        CREATE TABLE IF NOT EXISTS blobs (
          storage_key TEXT PRIMARY KEY, dedupe_domain TEXT NOT NULL, sha256 TEXT NOT NULL,
          blob_path TEXT NOT NULL, key_id TEXT NOT NULL, ref_count INTEGER NOT NULL,
          created_at INTEGER NOT NULL, UNIQUE(dedupe_domain, sha256)
        );
        CREATE INDEX IF NOT EXISTS attachments_expiry_idx ON attachments(expires_at, status);
        CREATE INDEX IF NOT EXISTS attachments_domain_sha_idx ON attachments(dedupe_domain, sha256);
        CREATE TABLE IF NOT EXISTS jobs (
          id TEXT PRIMARY KEY, attachment_id TEXT NOT NULL, kind TEXT NOT NULL,
          status TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,
          payload TEXT NOT NULL DEFAULT '{}', error_code TEXT NOT NULL DEFAULT '',
          created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
          FOREIGN KEY(attachment_id) REFERENCES attachments(id) ON DELETE CASCADE
        );
        CREATE INDEX IF NOT EXISTS jobs_status_idx ON jobs(status, created_at);
        CREATE TABLE IF NOT EXISTS evidence (
          id TEXT PRIMARY KEY, attachment_id TEXT NOT NULL, source_type TEXT NOT NULL,
          original_content TEXT NOT NULL, current_content TEXT NOT NULL,
          locator TEXT NOT NULL DEFAULT '{}', confidence REAL,
          parser TEXT NOT NULL, version INTEGER NOT NULL DEFAULT 1,
          confirmed INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL,
          updated_at INTEGER NOT NULL,
          FOREIGN KEY(attachment_id) REFERENCES attachments(id) ON DELETE CASCADE
        );
        CREATE INDEX IF NOT EXISTS evidence_attachment_idx ON evidence(attachment_id, version);
        CREATE VIRTUAL TABLE IF NOT EXISTS evidence_fts USING fts5(
          evidence_id UNINDEXED, attachment_id UNINDEXED, content,
          tokenize='unicode61'
        );
        CREATE TABLE IF NOT EXISTS document_sections (
          id TEXT PRIMARY KEY, attachment_id TEXT NOT NULL, version_id TEXT NOT NULL,
          parent_id TEXT, level INTEGER NOT NULL, title TEXT NOT NULL,
          section_path TEXT NOT NULL, page_start INTEGER, page_end INTEGER,
          line_start INTEGER, line_end INTEGER,
          summary TEXT NOT NULL, extractive_summary TEXT NOT NULL DEFAULT '',
          llm_summary TEXT NOT NULL DEFAULT '', summary_type TEXT NOT NULL DEFAULT '',
          summary_model TEXT NOT NULL DEFAULT '', summary_prompt_version TEXT NOT NULL DEFAULT '',
          summary_input_hash TEXT NOT NULL DEFAULT '', summary_status TEXT NOT NULL DEFAULT 'not_requested',
          evidence_ids TEXT NOT NULL, own_block_ids TEXT NOT NULL DEFAULT '[]',
          subtree_block_ids TEXT NOT NULL DEFAULT '[]', navigation_text TEXT NOT NULL DEFAULT '',
          quality TEXT NOT NULL, provenance TEXT NOT NULL DEFAULT 'native', ordinal INTEGER NOT NULL,
          created_at INTEGER NOT NULL,
          FOREIGN KEY(attachment_id) REFERENCES attachments(id) ON DELETE CASCADE
        );
        CREATE INDEX IF NOT EXISTS document_sections_attachment_idx
          ON document_sections(attachment_id, ordinal);
        CREATE INDEX IF NOT EXISTS document_sections_version_idx
          ON document_sections(version_id);
        CREATE VIRTUAL TABLE IF NOT EXISTS document_sections_fts USING fts5(
          section_id UNINDEXED, attachment_id UNINDEXED, search_text,
          tokenize='unicode61'
        );
        CREATE TABLE IF NOT EXISTS evidence_revisions (
          id TEXT PRIMARY KEY, evidence_id TEXT NOT NULL, attachment_id TEXT NOT NULL,
          previous_content TEXT NOT NULL, corrected_content TEXT NOT NULL,
          reason TEXT NOT NULL DEFAULT '', actor_id TEXT NOT NULL,
          from_version INTEGER NOT NULL, to_version INTEGER NOT NULL, created_at INTEGER NOT NULL,
          FOREIGN KEY(evidence_id) REFERENCES evidence(id) ON DELETE CASCADE
        );
        CREATE TABLE IF NOT EXISTS derivatives (
          id TEXT PRIMARY KEY, attachment_id TEXT NOT NULL, kind TEXT NOT NULL,
          locator TEXT NOT NULL DEFAULT '{}', mime_type TEXT NOT NULL,
          blob_path TEXT NOT NULL, key_id TEXT NOT NULL, created_at INTEGER NOT NULL,
          FOREIGN KEY(attachment_id) REFERENCES attachments(id) ON DELETE CASCADE
        );
        CREATE INDEX IF NOT EXISTS derivatives_attachment_idx ON derivatives(attachment_id, kind);
        CREATE TABLE IF NOT EXISTS parsed_documents (
          attachment_id TEXT PRIMARY KEY REFERENCES attachments(id) ON DELETE CASCADE,
          payload TEXT NOT NULL
        );
