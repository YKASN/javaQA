CREATE TABLE app_persistence_blobs (
 object_key VARCHAR(200) PRIMARY KEY, content LONGBLOB NOT NULL, content_hash VARCHAR(64) NOT NULL,
 size_bytes BIGINT NOT NULL, metadata TEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
