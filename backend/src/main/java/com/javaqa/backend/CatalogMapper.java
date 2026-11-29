package com.javaqa.backend;

import org.apache.ibatis.annotations.*;

@Mapper
public interface CatalogMapper {
    @Insert(value="INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES(#{user},#{site},#{space},#{read},#{now}) ON DUPLICATE KEY UPDATE can_read=VALUES(can_read),updated_at=VALUES(updated_at)",databaseId="mysql")
    @Insert(value="MERGE INTO app_space_grants(user_id,site,space_id,can_read,updated_at) KEY(user_id,site,space_id) VALUES(#{user},#{site},#{space},#{read},#{now})",databaseId="h2")
    int grant(@Param("user") String user,@Param("site") String site,@Param("space") String space,@Param("read") boolean read,@Param("now") long now);

    @Insert(value="INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES(#{id},#{site},#{space},FALSE,#{version},#{hash},#{token},#{now}) ON DUPLICATE KEY UPDATE site=VALUES(site),space_id=VALUES(space_id),active=FALSE,source_version=VALUES(source_version),content_hash=VALUES(content_hash),sync_token=VALUES(sync_token),updated_at=VALUES(updated_at)",databaseId="mysql")
    @Insert(value="MERGE INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) KEY(doc_id) VALUES(#{id},#{site},#{space},FALSE,#{version},#{hash},#{token},#{now})",databaseId="h2")
    int stage(@Param("id") String id,@Param("site") String site,@Param("space") String space,@Param("version") String version,@Param("hash") String hash,@Param("token") String token,@Param("now") long now);
}
