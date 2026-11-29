package com.javaqa.backend;

import org.apache.ibatis.annotations.*;

@Mapper
public interface AsyncMapper {
    @Insert(value="INSERT INTO app_async_resources(resource_key,kind,desired_seq,tombstone) VALUES(#{key},#{kind},0,FALSE) ON DUPLICATE KEY UPDATE resource_key=VALUES(resource_key)",databaseId="mysql")
    @Insert(value="MERGE INTO app_async_resources r USING (VALUES(#{key},#{kind})) v(k,t) ON r.resource_key=v.k WHEN NOT MATCHED THEN INSERT(resource_key,kind,desired_seq,tombstone) VALUES(v.k,v.t,0,FALSE)",databaseId="h2")
    int resource(@Param("key") String key,@Param("kind") String kind);
}
