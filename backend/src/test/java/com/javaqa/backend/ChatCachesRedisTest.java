package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.connection.*;
import org.springframework.data.redis.connection.lettuce.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@EnabledIfSystemProperty(named="chat.redis.port",matches="\\d+")
class ChatCachesRedisTest {
    final Json json=new Json(new ObjectMapper());LettuceConnectionFactory factory;StringRedisTemplate redis;RedissonClient locks;ChatCaches caches;
    @BeforeEach void setup(){
        int port=Integer.getInteger("chat.redis.port");
        factory=new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1",port),LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(300)).build());factory.afterPropertiesSet();factory.start();redis=new StringRedisTemplate(factory);redis.afterPropertiesSet();
        var config=new Config().setThreads(2).setNettyThreads(2);config.useSingleServer().setAddress("redis://127.0.0.1:"+port).setConnectionMinimumIdleSize(1).setConnectionPoolSize(4).setSubscriptionConnectionMinimumIdleSize(1).setSubscriptionConnectionPoolSize(2);locks=Redisson.create(config);
        var settings=new ChatCacheSettings(true,true,true,true,true,"shadow","messages",12,262144,1,2,"javaqa:test:"+UUID.randomUUID());
        caches=new ChatCaches(redis,json,settings,new StaticListableBeanFactory(Map.of("locks",locks)).getBeanProvider(RedissonClient.class));
    }
    @AfterEach void close(){if(locks!=null)locks.shutdown();if(factory!=null)factory.destroy();}
    @Test void pipelineListDigestPartialEvictionAndTtl()throws Exception{
        String key=caches.key("context","version1");var calls=new AtomicInteger();
        java.util.function.Supplier<com.fasterxml.jackson.databind.JsonNode> load=()->{calls.incrementAndGet();return json.array().add(json.object().put("text","Saved context"));};
        assertEquals(load.get(),caches.get(key,true,load,1));calls.set(0);
        caches.get(key,true,load,1);assertEquals(0,calls.get());
        assertEquals(1L,redis.opsForList().size(key));assertTrue(redis.getExpire(key)>0);
        redis.delete(key);caches.get(key,true,load,1);assertEquals(1,calls.get());
        redis.opsForList().set(key,0,"{broken");caches.get(key,true,load,1);assertEquals(2,calls.get());
        Thread.sleep(2300);caches.get(key,true,load,1);assertEquals(3,calls.get());
    }
    @Test void oneHundredConcurrentReadersShareOneBuild()throws Exception{
        var count=new AtomicInteger();var ready=new CountDownLatch(1);String key=caches.key("detail","v1");
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var futures=new ArrayList<Future<com.fasterxml.jackson.databind.JsonNode>>();
            for(int i=0;i<100;i++)futures.add(pool.submit(()->{ready.await();return caches.get(key,false,()->{count.incrementAndGet();try{Thread.sleep(100);}catch(InterruptedException e){Thread.currentThread().interrupt();}return json.array().add("Complete history");},60);}));
            ready.countDown();for(var result:futures)assertEquals("Complete history",result.get(5,TimeUnit.SECONDS).get(0).asText());
        }
        assertEquals(1,count.get());
    }
    @Test void expiryOfBuildClaimPreventsStalePublication()throws Exception{
        String key=caches.key("detail","v1");
        var result=caches.get(key,false,()->{redis.opsForValue().set(key+":claim","another-builder",Duration.ofSeconds(2));return json.array().add("old");},60);
        assertEquals("old",result.get(0).asText());assertFalse(redis.hasKey(key));assertEquals(1L,caches.metrics().get("stale_builder"));
        caches.absentConfirmed("alice","chat","missing");assertTrue(caches.absent("alice","chat","missing"));assertFalse(caches.absent("bob","chat","missing"));
        caches.forgetAbsent("alice","chat","missing");assertFalse(caches.absent("alice","chat","missing"));
    }
    @Test void oversizeContentBypassesWithoutTruncation(){
        String key=caches.key("detail","large");String text="x".repeat(270000);
        assertEquals(text,caches.get(key,false,()->json.node(text),60).asText());assertFalse(redis.hasKey(key));
    }
    @Test void offlineRedisFallsBackToAuthoritativeLoader(){
        var offlineFactory=new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1",1),LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(100)).build());
        offlineFactory.afterPropertiesSet();offlineFactory.start();
        try{
            var offline=new ChatCaches(new StringRedisTemplate(offlineFactory),json,caches.settings,new StaticListableBeanFactory().getBeanProvider(RedissonClient.class));
            assertEquals("Database result",offline.get(offline.key("detail","offline"),false,()->json.node("Database result"),60).asText());
            assertTrue(offline.metrics().getOrDefault("redis_bypass",0L)>0);
        }finally{offlineFactory.destroy();}
    }
    @Test void lateFillOfOldVersionCannotHideACommittedMessage()throws Exception{
        var fixture=new ChatContextHistoryTest();fixture.setup("sync");fixture.append("first","user");
        var db=spy(fixture.db);var selected=new CountDownLatch(1);var resume=new CountDownLatch(1);var once=new java.util.concurrent.atomic.AtomicBoolean(true);
        String sql="SELECT * FROM app_messages WHERE chat_id=? ORDER BY seq DESC LIMIT 24";
        doAnswer(call->{var rows=fixture.db.queryForList(sql,"chat");if(once.getAndSet(false)){selected.countDown();assertTrue(resume.await(2,TimeUnit.SECONDS));}return rows;})
            .when(db).queryForList(eq(sql),eq("chat"));
        var reader=new ChatContextReader(new Store(db,json,fixture.history),caches,json);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var result=pool.submit(()->reader.read("alice","chat",2));
            assertTrue(selected.await(3,TimeUnit.SECONDS));fixture.append("second","assistant");resume.countDown();
            assertEquals(List.of("first","second"),result.get(5,TimeUnit.SECONDS).stream().map(row->row.get("id")).toList());
            assertEquals(2,reader.read("alice","chat",3).size());
        }
    }
    @Test void cleanupRemovesExpiredMetadataWithoutTouchingAnotherNamespace(){
        String key=caches.key("detail","expired");redis.opsForValue().set(key,"[]");redis.opsForValue().set(key+":meta",json.write(Map.of("hard_expires_at",1)));
        String other="javaqa:unrelated-test:"+UUID.randomUUID();redis.opsForValue().set(other,"keep",Duration.ofSeconds(5));
        caches.clean();assertFalse(redis.hasKey(key));assertFalse(redis.hasKey(key+":meta"));assertEquals("keep",redis.opsForValue().get(other));
        redis.delete(other);
    }
    @Test void combinedMaintenanceRebuildsIndexAndDoesNotExtendAnOldShortTtl(){
        caches.fastRead=false;
        String group="context:maintenance",index=caches.key("versions",group);
        String a=caches.key("context","a"),b=caches.key("context","b"),c=caches.key("context","c");
        var data=json.array().add(json.object().put("text","Immutable window"));
        caches.get(a,true,()->data,1,group);caches.get(b,true,()->data,1,group);
        redis.expire(a,Duration.ofMillis(400));redis.expire(a+":meta",Duration.ofMillis(400));
        caches.get(c,true,()->data,1,group);
        assertTrue(redis.getExpire(a,TimeUnit.MILLISECONDS)<=400);
        assertEquals(List.of(c,b),redis.opsForList().range(index,0,-1));
        redis.delete(index);ContextTrace.begin();
        try{assertEquals(data,caches.get(c,true,()->{fail("Hot read must not load");return null;},1,group));
            assertTrue(ContextTrace.snapshot().containsKey("redis_maintenance"));assertFalse(ContextTrace.snapshot().containsKey("redis_track"));}
        finally{ContextTrace.clear();}
        assertEquals(List.of(c),redis.opsForList().range(index,0,-1));
        long hard=json.read(redis.opsForValue().get(c+":meta")).path("hard_expires_at").asLong();
        assertTrue(redis.getExpire(c,TimeUnit.MILLISECONDS)<=hard-Json.now()+25);
        redis.opsForList().set(c,0,"{corrupt");
        assertEquals(data,caches.get(c,true,()->data,1,group));
    }
    @Test void legacyAndCombinedReadsReturnIdenticalContentWithDifferentMaintenanceSpans(){
        caches.fastRead=false;
        String group="context:compare",key=caches.key("context","compare");var value=json.array().add("Verified");
        caches.get(key,true,()->value,1,group);caches.legacyMaintenance=true;ContextTrace.begin();
        try{assertEquals(value,caches.get(key,true,()->value,1,group));assertTrue(ContextTrace.snapshot().containsKey("redis_touch"));assertTrue(ContextTrace.snapshot().containsKey("redis_track"));}
        finally{ContextTrace.clear();caches.legacyMaintenance=false;}
        ContextTrace.begin();try{assertEquals(value,caches.get(key,true,()->value,1,group));assertTrue(ContextTrace.snapshot().containsKey("redis_maintenance"));assertFalse(ContextTrace.snapshot().containsKey("redis_track"));}finally{ContextTrace.clear();}
    }
    @Test void atomicReadMaintainsVersionAndHardExpiryWithoutASecondRoundTrip(){
        String group="context:atomic",key=caches.key("context","atomic");var value=json.array().add("Authoritative text");
        caches.get(key,true,()->value,1,group);redis.delete(caches.key("versions",group));ContextTrace.begin();
        try{
            assertEquals(value,caches.get(key,true,()->{fail("A hot read must not load");return null;},1,group));
            assertEquals(1L,ContextTrace.counts().get("redis_fetch_maintain"));assertFalse(ContextTrace.snapshot().containsKey("redis_maintenance"));
        }finally{ContextTrace.clear();}
        assertEquals(List.of(key),redis.opsForList().range(caches.key("versions",group),0,-1));
        long hard=json.read(redis.opsForValue().get(key+":meta")).path("hard_expires_at").asLong();
        assertTrue(redis.getExpire(key+":meta",TimeUnit.MILLISECONDS)<=hard-Json.now()+25);
        redis.opsForList().set(key,0,"\"Modified\"");
        assertEquals(value,caches.get(key,true,()->value,1,group));assertTrue(caches.metrics().get("corrupt")>0);
        var meta=json.read(redis.opsForValue().get(key+":meta"));((com.fasterxml.jackson.databind.node.ObjectNode)meta).put("hard_expires_at",1);
        redis.opsForValue().set(key+":meta",json.write(meta));var loads=new AtomicInteger();
        caches.get(key,true,()->{loads.incrementAndGet();return value;},1,group);assertEquals(1,loads.get());
    }
    @Test void compactModelWindowMatchesLegacyTextAndExcludesCurrentTurn()throws Exception{
        var fixture=new ChatContextHistoryTest();fixture.setup("sync");
        fixture.append("u1","user");fixture.append("a1","assistant");fixture.append("u2","user");fixture.append("u3","user");fixture.append("a3","assistant");fixture.append("current","user");
        var settings=new ChatCacheSettings(true,false,false,false,false,"off","rounds",2,262144,600,1800,"javaqa:test:compact:"+UUID.randomUUID());
        var compact=new ChatCaches(redis,json,settings,new StaticListableBeanFactory(Map.of("locks",locks)).getBeanProvider(RedissonClient.class));
        var reader=new ChatContextReader(fixture.store,compact,json);
        var expected=reader.read("alice","chat",6);var actual=reader.forModel("alice","chat",6);
        assertEquals(List.of("u2","u3","a3"),actual.stream().map(r->r.get("id")).toList());
        assertEquals(expected.stream().map(r->ChatContextReader.text(json.read(r.get("parts").toString()))).toList(),actual.stream().map(r->r.get("context_text")).toList());
        long before=compact.metrics().get("context_sql_load");reader.forModel("alice","chat",6);assertEquals(before,compact.metrics().get("context_sql_load"));
        String key=compact.contextKey("chat",1,6);assertFalse(redis.opsForList().range(key,0,-1).getFirst().contains("\"parts\""));
        assertNotEquals(key,compact.key("context","chat:1:6:rounds:2"));
        assertThrows(ApiException.class,()->reader.forModel("bob","chat",6));
    }

}
