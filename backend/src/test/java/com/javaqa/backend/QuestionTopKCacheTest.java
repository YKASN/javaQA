package com.javaqa.backend;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.RedisScript;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class QuestionTopKCacheTest {
 @TempDir Path temp;
 final Json json=new Json(new ObjectMapper());final String contract="b".repeat(64);
 DepartmentAccess policy() throws Exception {
  Path file=temp.resolve("policy.json");
  Files.writeString(file,"""
   {"site":"example.atlassian.net","departments":{"RAG":{"space_key":"RAG","space_id":"1867781"},"raws":{"space_key":"raws","space_id":"9002"}},
   "users":{"alice":{"role":"employee","department":"RAG"},"bob":{"role":"employee","department":"raws"},"boss":{"role":"supervisor"}}}
   """);
  return new DepartmentAccess(json,json.read(Files.readString(file)));
 }
 String entry(){return json.write(Map.of("schema","space-id-v2","id","a".repeat(64),"question","When is review due?","top5",List.of(Map.of("doc_id","doc1","source_type","knowledge","content_hash","c".repeat(64),"source_version",1))));}
 SpaceAccess access(){
  var access=mock(SpaceAccess.class);when(access.access(anyString(),any())).thenReturn(Map.of("sources",Map.of("doc1",Map.of("site","example.atlassian.net","space_id","1867781","source_version","1","content_hash","c".repeat(64)))));
  when(access.access(eq("bob"),any())).thenReturn(Map.of("sources",Map.of()));
  when(access.readableSpaces(anyString())).thenReturn(List.of(Map.of("site","example.atlassian.net","space_id","1867781")));
  when(access.readableSpaces("bob")).thenReturn(List.of(Map.of("site","example.atlassian.net","space_id","9002")));return access;
 }
 @Test void disabledOutsidePerformanceAndInvalidEvidenceRejected() throws Exception {
  var redis=mock(StringRedisTemplate.class);var cache=new QuestionTopKCache(redis,json,true,false,"javaqa:test:questions",access());
  assertTrue(json.node(cache.list("alice",contract)).path("entries").isEmpty());
  assertEquals(Map.of("stored",false),cache.put("alice",contract,json.read(entry())));verifyNoInteractions(redis);
  assertThrows(ApiException.class,()->cache.put("alice",contract,json.read("{}")));
  assertThrows(ApiException.class,()->cache.list("alice","bad"));
 }
 @SuppressWarnings("unchecked") @Test void boundedAtomicWriteUsesServerSpaceIds() throws Exception {
  var redis=mock(StringRedisTemplate.class);ListOperations<String,String> lists=mock(ListOperations.class);
  when(redis.opsForList()).thenReturn(lists);when(lists.range(anyString(),eq(0L),eq(19L))).thenReturn(List.of("{broken"));
  var cache=new QuestionTopKCache(redis,json,true,true,"javaqa:test:questions",access());
  assertEquals(Map.of("stored",true),cache.put("alice",contract,json.read(entry())));
  verify(redis).execute(any(RedisScript.class),argThat(keys->keys.size()==1),argThat((String raw)->raw.contains("space-id-v2")&&raw.contains("expires_at")&&raw.contains("1867781")&&!raw.contains("required_level")&&!raw.contains("answer")));
  assertTrue(json.node(cache.list("alice",contract)).path("entries").isEmpty());
 }
 @SuppressWarnings("unchecked") @Test void currentSpaceExpiryAndOutage() throws Exception {
  var redis=mock(StringRedisTemplate.class);ListOperations<String,String> lists=mock(ListOperations.class);when(redis.opsForList()).thenReturn(lists);
  var cache=new QuestionTopKCache(redis,json,true,true,"javaqa:test:questions",access());
  var value=(com.fasterxml.jackson.databind.node.ObjectNode)json.read(entry());value.put("expires_at",System.currentTimeMillis()+300000);
  value.set("spaces",json.read("[{\"site\":\"example.atlassian.net\",\"space_id\":\"1867781\"}]"));
  when(lists.range(anyString(),eq(0L),eq(19L))).thenAnswer(inv->List.of(json.write(value)));
  assertEquals(1,json.node(cache.list("alice",contract)).path("entries").size());assertTrue(json.node(cache.list("bob",contract)).path("entries").isEmpty());
  assertEquals(1,json.node(cache.list("boss",contract)).path("entries").size());value.put("originating_role","supervisor");
  assertTrue(json.node(cache.get("alice",contract,"a".repeat(64))).path("authorized").asBoolean());assertTrue(json.node(cache.get("boss",contract,"a".repeat(64))).path("entry").isObject());
  value.put("expires_at",1);assertTrue(json.node(cache.list("boss",contract)).path("entries").isEmpty());
  when(lists.range(anyString(),eq(0L),eq(19L))).thenThrow(new IllegalStateException("offline"));assertTrue(json.node(cache.list("alice",contract)).path("entries").isEmpty());
 }
 @Test void sourceAccessUsesCurrentDepartmentAndSupervisorAcrossSpaces() throws Exception {
  var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
  new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource("schema.sql")).execute(ds);
  var factory=new org.mybatis.spring.SqlSessionFactoryBean();factory.setDataSource(ds);factory.setDatabaseIdProvider(new MyBatisConfiguration().databaseIdProvider());
  var configuration=new org.apache.ibatis.session.Configuration();configuration.setDatabaseId("h2");configuration.addMapper(SqlMapper.class);configuration.addMapper(CatalogMapper.class);configuration.setCallSettersOnNulls(true);configuration.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);factory.setConfiguration(configuration);
  var session=new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
  var db=new MyBatisDatabase(session.getMapper(SqlMapper.class));var store=new Store(db,json);var service=new SpaceAccess(store,policy(),session.getMapper(CatalogMapper.class));
  for(String user:List.of("alice","bob","boss"))db.update("INSERT INTO app_users(id,username,name,email) VALUES(?,?,?,?)",user,user,user,user+"@test.invalid");
  for(String[] row:List.of(new String[]{"rag","example.atlassian.net","1867781"},new String[]{"raw","example.atlassian.net","9002"},new String[]{"other","another.invalid","1867781"}))
   db.update("INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES(?,?,?,TRUE,'1',?,'token',1)",row[0],row[1],row[2],"c".repeat(64));
  assertEquals(json.read("[\"rag\"]"),json.node(service.access("alice",json.object())).path("allowed_doc_ids"));
  assertEquals(1,json.node(service.access("bob",json.object())).path("allowed_doc_ids").size());
  assertEquals(2,json.node(service.access("boss",json.object())).path("allowed_doc_ids").size());
  db.update("UPDATE app_users SET disabled=TRUE WHERE id='boss'");assertThrows(ApiException.class,()->service.access("boss",json.object()));
 }
}
