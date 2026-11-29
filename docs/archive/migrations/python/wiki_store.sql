-- Historical definitions only; not loaded by Flyway and never activated by this migration.
CREATE TABLE IF NOT EXISTS wiki_build_runs (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  status TEXT NOT NULL, input_hash TEXT NOT NULL,
                  generator_model TEXT NOT NULL, prompt_version TEXT NOT NULL,
                  created_at INTEGER NOT NULL, activated_at INTEGER,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision)
                );
                CREATE INDEX IF NOT EXISTS wiki_build_input
                  ON wiki_build_runs(source_scope,owner_id,knowledge_base_id,input_hash,status);
                CREATE UNIQUE INDEX IF NOT EXISTS wiki_one_published_run
                  ON wiki_build_runs(source_scope,owner_id,knowledge_base_id)
                  WHERE status='PUBLISHED';
                CREATE TABLE IF NOT EXISTS wiki_reviewed_releases (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  source_revision TEXT NOT NULL, review_sha256 TEXT NOT NULL,
                  reviewer TEXT NOT NULL, reviewed_on TEXT NOT NULL,
                  created_at INTEGER NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision)
                );
                CREATE TABLE IF NOT EXISTS wiki_build_documents (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  document_id TEXT NOT NULL, document_version_id TEXT NOT NULL,
                  content_sha256 TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,document_version_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_candidates (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  candidate_id TEXT NOT NULL, payload TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,candidate_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_candidate_sources (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  source_id TEXT NOT NULL, candidate_id TEXT NOT NULL,
                  document_id TEXT NOT NULL, document_version_id TEXT NOT NULL,
                  section_id TEXT NOT NULL, evidence_id TEXT NOT NULL,
                  support_quote TEXT NOT NULL, quote_start INTEGER NOT NULL,
                  quote_end INTEGER NOT NULL, evidence_sha256 TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,source_id,candidate_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_identities (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  identity_id TEXT NOT NULL, kind TEXT NOT NULL,
                  canonical_name TEXT NOT NULL, slug TEXT NOT NULL,
                  category TEXT, description TEXT NOT NULL,
                  candidate_ids TEXT NOT NULL, source_ids TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,identity_id),
                  UNIQUE(source_scope,owner_id,knowledge_base_id,revision,slug)
                );
                CREATE TABLE IF NOT EXISTS wiki_identity_aliases (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  identity_id TEXT NOT NULL, alias TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,identity_id,alias)
                );
                CREATE TABLE IF NOT EXISTS wiki_folders (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  folder_id TEXT NOT NULL, title TEXT NOT NULL,
                  parent_id TEXT, depth INTEGER NOT NULL, manual INTEGER NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,folder_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_pages (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, page_id TEXT NOT NULL,
                  page_type TEXT NOT NULL, slug TEXT NOT NULL, title TEXT NOT NULL,
                  identity_id TEXT, PRIMARY KEY(source_scope,owner_id,knowledge_base_id,page_id),
                  UNIQUE(source_scope,owner_id,knowledge_base_id,slug)
                );
                CREATE TABLE IF NOT EXISTS wiki_page_revisions (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, page_type TEXT NOT NULL, slug TEXT NOT NULL,
                  title TEXT NOT NULL, identity_id TEXT,
                  status TEXT NOT NULL, summary TEXT NOT NULL,
                  folder_id TEXT, document_version_ids TEXT NOT NULL,
                  input_hash TEXT NOT NULL, generator_model TEXT NOT NULL,
                  prompt_version TEXT NOT NULL, payload TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_page_claims (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, claim_id TEXT NOT NULL, section_heading TEXT NOT NULL,
                  claim_text TEXT NOT NULL, verdict TEXT, reason_code TEXT, reason TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id,claim_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_page_sources (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, claim_id TEXT NOT NULL, source_id TEXT NOT NULL,
                  document_id TEXT NOT NULL, document_version_id TEXT NOT NULL,
                  section_id TEXT NOT NULL, evidence_id TEXT NOT NULL,
                  support_quote TEXT NOT NULL, quote_start INTEGER NOT NULL,
                  quote_end INTEGER NOT NULL, evidence_sha256 TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id,claim_id,source_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_page_links (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, target_page_id TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id,target_page_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_page_issues (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  issue_index INTEGER NOT NULL, code TEXT NOT NULL, message TEXT NOT NULL,
                  target_kind TEXT NOT NULL, target_id TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,issue_index)
                );
                CREATE TABLE IF NOT EXISTS wiki_claim_audits (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, audit_round INTEGER NOT NULL,
                  claim_id TEXT NOT NULL, claim_text TEXT NOT NULL,
                  source_ids TEXT NOT NULL, verdict TEXT NOT NULL,
                  reason_code TEXT NOT NULL, reason TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id,audit_round,claim_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_claim_repairs (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, repair_round INTEGER NOT NULL,
                  original_claim_id TEXT NOT NULL, original_text TEXT NOT NULL,
                  action TEXT NOT NULL, repaired_claim_id TEXT NOT NULL,
                  repaired_text TEXT NOT NULL, source_ids TEXT NOT NULL,
                  reason TEXT NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id,repair_round,original_claim_id)
                );
                CREATE VIRTUAL TABLE IF NOT EXISTS wiki_pages_fts USING fts5(
                  page_id UNINDEXED, source_scope UNINDEXED, owner_id UNINDEXED,
                  knowledge_base_id UNINDEXED, revision UNINDEXED, search_text
                );
                CREATE TABLE IF NOT EXISTS wiki_page_vectors (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, revision TEXT NOT NULL,
                  page_id TEXT NOT NULL, model_id TEXT NOT NULL,
                  embedding BLOB NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,revision,page_id,model_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_llm_completion_cache (
                  cache_key TEXT PRIMARY KEY, model TEXT NOT NULL,
                  schema_name TEXT NOT NULL, response TEXT NOT NULL,
                  created_at INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS wiki_jobs (
                  job_id TEXT PRIMARY KEY, idempotency_key TEXT NOT NULL UNIQUE,
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, document_id TEXT NOT NULL,
                  document_version_id TEXT NOT NULL, content_sha256 TEXT NOT NULL,
                  stage TEXT NOT NULL, status TEXT NOT NULL, attempt INTEGER NOT NULL,
                  lease_generation INTEGER NOT NULL DEFAULT 0,
                  max_attempts INTEGER NOT NULL, next_retry_at INTEGER NOT NULL,
                  lease_owner TEXT NOT NULL, lease_expires_at INTEGER NOT NULL,
                  payload TEXT NOT NULL, last_error TEXT NOT NULL,
                  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS wiki_jobs_ready
                  ON wiki_jobs(status,next_retry_at,lease_expires_at,created_at);
                CREATE TABLE IF NOT EXISTS wiki_pending_ops (
                  op_id TEXT PRIMARY KEY, source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, document_id TEXT NOT NULL,
                  document_version_id TEXT NOT NULL, content_sha256 TEXT NOT NULL,
                  op_type TEXT NOT NULL DEFAULT 'UPSERT',
                  coalesced_count INTEGER NOT NULL, requested_at INTEGER NOT NULL,
                  UNIQUE(source_scope,owner_id,knowledge_base_id,document_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_source_tombstones (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, document_id TEXT NOT NULL,
                  document_version_id TEXT NOT NULL, deleted_at INTEGER NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,document_id)
                );
                CREATE TABLE IF NOT EXISTS wiki_dead_letters (
                  dead_letter_id TEXT PRIMARY KEY, job_id TEXT NOT NULL, stage TEXT NOT NULL,
                  payload TEXT NOT NULL, error TEXT NOT NULL, attempts INTEGER NOT NULL,
                  created_at INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS wiki_identity_claims (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, slug TEXT NOT NULL,
                  worker_id TEXT NOT NULL, lease_expires_at INTEGER NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id,slug)
                );
                CREATE TABLE IF NOT EXISTS wiki_finalize_requests (
                  source_scope TEXT NOT NULL, owner_id TEXT NOT NULL,
                  knowledge_base_id TEXT NOT NULL, status TEXT NOT NULL,
                  generation INTEGER NOT NULL, requested_at INTEGER NOT NULL,
                  PRIMARY KEY(source_scope,owner_id,knowledge_base_id)
                );
