package com.javaqa.backend;

import java.util.*;
import org.apache.ibatis.annotations.*;

/** Durable document, artifact and encrypted attachment storage. SQL values are bound by MyBatis. */
@Mapper
public interface PersistenceMapper {
    @Select("SELECT * FROM app_kb_documents WHERE doc_id=#{id}")
    Map<String,Object> document(String id);
    @Select("SELECT doc_id,payload,content_hash,revision,active FROM app_kb_documents WHERE doc_id>#{after} ORDER BY doc_id LIMIT #{limit}")
    List<Map<String,Object>> documents(@Param("after") String after,@Param("limit") int limit);
    @Insert("INSERT INTO app_kb_documents(doc_id,payload,content_hash,revision,active,updated_at) VALUES(#{id},#{payload},#{hash},1,#{active},#{now})")
    int insertDocument(@Param("id") String id,@Param("payload") String payload,@Param("hash") String hash,@Param("active") boolean active,@Param("now") long now);
    @Update("UPDATE app_kb_documents SET payload=#{payload},content_hash=#{hash},revision=revision+1,active=#{active},updated_at=#{now} WHERE doc_id=#{id} AND revision=#{revision}")
    int updateDocument(@Param("id") String id,@Param("payload") String payload,@Param("hash") String hash,@Param("active") boolean active,@Param("revision") long revision,@Param("now") long now);
    @Delete("DELETE FROM app_kb_chunks WHERE doc_id=#{id}") int clearChunks(String id);
    @Insert("INSERT INTO app_kb_chunks(doc_id,chunk_id,chunk_index,payload,index_text) VALUES(#{doc},#{id},#{index},#{payload},#{text})")
    int chunk(@Param("doc") String doc,@Param("id") String id,@Param("index") int index,@Param("payload") String payload,@Param("text") String text);
    @Select("<script>SELECT c.doc_id,c.chunk_id,c.payload,c.index_text FROM app_kb_chunks c JOIN app_kb_documents d ON c.doc_id=d.doc_id WHERE d.active=TRUE AND c.doc_id IN <foreach collection='allowed' item='id' open='(' separator=',' close=')'>#{id}</foreach> AND (c.doc_id &gt; #{doc} OR (c.doc_id=#{doc} AND c.chunk_id &gt; #{chunk})) ORDER BY c.doc_id,c.chunk_id LIMIT #{limit}</script>")
    List<Map<String,Object>> chunks(@Param("doc") String doc,@Param("chunk") String chunk,@Param("limit") int limit,@Param("allowed") List<String> allowed);
    @Select("SELECT revision FROM app_persistence_state WHERE id=1") long revision();
    @Select("SELECT c.doc_id,c.chunk_id,c.payload,CASE WHEN d.active_build_id='' THEN d.doc_id ELSE d.active_build_id END AS build_id FROM app_kb_chunks c JOIN app_kb_documents d ON c.doc_id=d.doc_id WHERE d.active=TRUE AND (c.doc_id > #{doc} OR (c.doc_id=#{doc} AND c.chunk_id > #{chunk})) ORDER BY c.doc_id,c.chunk_id LIMIT 500")
    List<Map<String,Object>> sharedChunks(@Param("doc") String doc,@Param("chunk") String chunk);
    @Update("UPDATE app_persistence_state SET revision=revision+1 WHERE id=1") int changed();
    @Select("SELECT content,content_hash FROM app_attachment_blobs WHERE attachment_id=#{id}")
    @Results({@Result(column="content",property="content",javaType=byte[].class,jdbcType=org.apache.ibatis.type.JdbcType.BLOB),@Result(column="content_hash",property="content_hash",javaType=String.class)})
    Map<String,Object> blob(String id);
    @Insert("INSERT INTO app_attachment_blobs(attachment_id,content,content_hash) VALUES(#{id},#{content},#{hash})")
    int blobInsert(@Param("id") String id,@Param("content") byte[] content,@Param("hash") String hash);
    @Delete("DELETE FROM app_attachment_blobs WHERE attachment_id=#{id}") int blobDelete(String id);
    @Select("SELECT payload,content_hash,revision FROM app_persistence_objects WHERE namespace=#{namespace} AND object_key=#{key}")
    Map<String,Object> object(@Param("namespace") String namespace,@Param("key") String key);
    @Insert("INSERT INTO app_persistence_objects(namespace,object_key,payload,content_hash,revision) VALUES(#{namespace},#{key},#{payload},#{hash},1)")
    int objectInsert(@Param("namespace") String namespace,@Param("key") String key,@Param("payload") String payload,@Param("hash") String hash);
    @Update("UPDATE app_persistence_objects SET payload=#{payload},content_hash=#{hash},revision=revision+1 WHERE namespace=#{namespace} AND object_key=#{key} AND revision=#{revision}")
    int objectUpdate(@Param("namespace") String namespace,@Param("key") String key,@Param("payload") String payload,@Param("hash") String hash,@Param("revision") long revision);
    @Select("SELECT content_hash,size_bytes,metadata FROM app_persistence_blobs WHERE object_key=#{key}") Map<String,Object> binaryHead(String key);
    @Insert("INSERT INTO app_persistence_blobs(object_key,content,content_hash,size_bytes,metadata) VALUES(#{key},#{content},#{hash},#{size},#{metadata})")
    int binaryInsert(@Param("key") String key,@Param("content") byte[] content,@Param("hash") String hash,@Param("size") long size,@Param("metadata") String metadata);
}
