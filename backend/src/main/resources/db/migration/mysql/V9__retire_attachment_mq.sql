-- Apply with old application/consumers stopped. Preserve historical rows and schema.
SET @attachment_retired_at = CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS UNSIGNED);
UPDATE app_async_attempts a JOIN app_async_jobs j ON a.job_id=j.job_id
SET a.status='CANCELLED',a.finished_at=@attachment_retired_at,a.error_code='attachment_direct_tool'
WHERE j.kind='ATTACHMENT' AND a.status='RUNNING';
UPDATE app_async_outbox o JOIN app_async_jobs j ON o.job_id=j.job_id
SET o.status='DONE',o.lease_until=0 WHERE j.kind='ATTACHMENT';
UPDATE app_async_jobs SET status='CANCELLED',lease_until=0,updated_at=@attachment_retired_at,error_code='attachment_direct_tool'
WHERE kind='ATTACHMENT' AND status IN ('QUEUED','RETRY_WAIT','RUNNING');
UPDATE app_async_budget SET pending_count=0,pending_bytes=0 WHERE kind='ATTACHMENT';
UPDATE app_attachments SET status='failed',error_code='attachment_direct_retry_required',evidence_version=evidence_version+1
WHERE parse_job_id IS NOT NULL AND status IN ('queued','parsing') AND deleted=FALSE;
UPDATE app_attachments SET parse_job_id=NULL WHERE parse_job_id IS NOT NULL;
