-- Accepted 50 MiB originals can yield more than MEDIUMTEXT's 16 MiB of extracted text.
-- RPC/result and process limits remain enforced; original schemas are preserved.
ALTER TABLE app_attachments MODIFY COLUMN evidence LONGTEXT NOT NULL;
