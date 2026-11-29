package com.javaqa.backend;

import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Isolated real Redis + H2 + real HTTP. No model, production schema or source grants. */
@EnabledIfSystemProperty(named="identity.redis.port",matches="\\d+")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.datasource.url=jdbc:h2:mem:identity-redis;DB_CLOSE_DELAY=-1",
    "javaqa.identity-redis.enabled=true","javaqa.secure-cookies=false","javaqa.allow-dev-login=true",
    "javaqa.performance-test-enabled=true","javaqa.context.diagnostics=true",
    "javaqa.agent-api-key=test-agent-key","javaqa.agent-internal-token=0123456789abcdef0123456789abcdef",
    "javaqa.internal-token=backend-token-0123456789abcdef0123456789",
    "javaqa.sso-secret=sso-secret-0123456789abcdef0123456789",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s=",
    "javaqa.catalog-token=publisher-token-0123456789abcdef0123456789"})
class IdentityRedisTest {
    static final String NAMESPACE="javaqa:identity-test:"+UUID.randomUUID();
    @DynamicPropertySource static void settings(DynamicPropertyRegistry r){
        r.add("spring.data.redis.port",()->Integer.getInteger("identity.redis.port"));
        r.add("javaqa.identity-redis.namespace",()->NAMESPACE);
    }
    @Autowired Store store;
    @Autowired IdentityState identities;
    @Autowired StringRedisTemplate redis;
    @Autowired PlatformTransactionManager manager;
    @Autowired SessionRepository<?> sessions;
    @Autowired ExecutionRegistry executions;
    @MockitoSpyBean MyBatisDatabase db;
    @LocalServerPort int port;
    String actor,chat;
    @BeforeEach void seed(){
        actor="id-"+UUID.randomUUID();chat="chat-"+UUID.randomUUID();
        db.update("INSERT INTO app_users(id,username,name,email) VALUES(?,?,?,?)",actor,actor,"Alice","alice@example.invalid");
        db.update("INSERT INTO app_chats(id,owner_id,title,created_at,updated_at) VALUES(?,?,?,0,0)",chat,actor,"Hot chat");
    }
    @Test void hotOwnedReadsPerformZeroSqlAndWritesRevokeImmediately(){
        store.owned(actor,chat);clearInvocations(db);
        for(int i=0;i<100;i++){store.user(actor);assertEquals("Hot chat",store.owned(actor,chat).get("title"));}
        verifyNoInteractions(db);
        db.update("UPDATE app_users SET disabled=TRUE WHERE id=?",actor);
        assertEquals(403,assertThrows(ApiException.class,()->store.user(actor)).status);
        assertEquals(403,assertThrows(ApiException.class,()->store.owned(actor,chat)).status);
        db.update("UPDATE app_users SET disabled=FALSE WHERE id=?",actor);store.owned(actor,chat);
        db.update("UPDATE app_chats SET revision=revision+1 WHERE id=?",chat);
        assertEquals(2,store.number(store.owned(actor,chat),"revision"));
    }
    @Test void ownershipDeleteAndBulkWritesInvalidate(){
        String bob="bob-"+UUID.randomUUID();db.update("INSERT INTO app_users(id,username,name,email) VALUES(?,?,?,?)",bob,bob,"Bob","bob@example.invalid");
        store.owned(actor,chat);db.update("UPDATE app_chats SET owner_id=? WHERE id=?",bob,chat);
        assertEquals(404,assertThrows(ApiException.class,()->store.owned(actor,chat)).status);
        store.owned(bob,chat);db.update("UPDATE app_chats SET title='Bulk changed' WHERE owner_id=?",bob);
        assertEquals("Bulk changed",store.owned(bob,chat).get("title"));
        db.update("DELETE FROM app_chats WHERE id=?",chat);
        assertEquals(404,assertThrows(ApiException.class,()->store.owned(bob,chat)).status);
    }
    @Test void rollbackAndTransactionReadsNeverPublishUncommittedState(){
        store.user(actor);
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            db.update("UPDATE app_users SET name='Uncommitted' WHERE id=?",actor);
            assertEquals("Uncommitted",store.user(actor).get("name"));tx.setRollbackOnly();
        });
        assertEquals("Alice",store.user(actor).get("name"));
        new TransactionTemplate(manager).executeWithoutResult(tx->db.update("UPDATE app_users SET name='Committed' WHERE id=?",actor));
        assertEquals("Committed",store.user(actor).get("name"));
    }
    @Test void lateLoaderCannotRestorePreMutationUser()throws Exception{
        var selected=new CountDownLatch(1);var resume=new CountDownLatch(1);var calls=new AtomicInteger();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var future=pool.submit(()->identities.user(actor,()->{
                var row=store.one("SELECT * FROM app_users WHERE id=?",actor);
                if(calls.getAndIncrement()==0){selected.countDown();try{assertTrue(resume.await(4,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}}
                return row;
            }));
            assertTrue(selected.await(4,TimeUnit.SECONDS));db.update("UPDATE app_users SET disabled=TRUE WHERE id=?",actor);resume.countDown();
            assertTrue(store.flag(future.get(5,TimeUnit.SECONDS),"disabled"));
        }
        assertEquals(403,assertThrows(ApiException.class,()->store.user(actor)).status);
    }
    @Test void unrelatedChatMutationKeepsOtherHotEntity(){
        String other="other-"+UUID.randomUUID();db.update("INSERT INTO app_chats(id,owner_id,title,created_at,updated_at) VALUES(?,?,?,0,0)",other,actor,"Other");
        store.owned(actor,chat);store.owned(actor,other);db.update("UPDATE app_chats SET title=? WHERE id=?","New",other);
        clearInvocations(db);store.owned(actor,chat);verifyNoInteractions(db);
    }
    @Test void failedSqlAndQuotedQuestionMarkStillInvalidateCorrectEntity(){
        store.user(actor);
        assertThrows(RuntimeException.class,()->db.update("UPDATE app_users SET name=NULL WHERE id=?",actor));
        assertEquals("Alice",store.user(actor).get("name"));
        db.update("UPDATE app_users SET name='Why?' WHERE id=?",actor);
        assertEquals("Why?",store.user(actor).get("name"));
    }
    @Test void processRestartNamespaceCannotReuseOldProfile(){
        store.user(actor);
        var fresh=new IdentityState(redis,store.json,true,NAMESPACE,1800);var loads=new AtomicInteger();
        fresh.user(actor,()->{loads.incrementAndGet();return store.one("SELECT * FROM app_users WHERE id=?",actor);});
        assertEquals(1,loads.get());
    }
    @Test void retainedExecutionSessionCannotSurviveRepositoryLogout(){
        identities.beginRequest();
        var session=sessions.createSession();session.setAttribute("actorId",actor);save(session);
        var held=new MockHttpSession(null,session.getId());held.setAttribute("actorId",actor);
        String execution=UUID.randomUUID().toString();executions.registerProbe(execution,actor,chat,1,"token",held);
        try{executions.check(execution,"token",actor);sessions.deleteById(session.getId());
            assertEquals(401,assertThrows(ApiException.class,()->executions.check(execution,"token",actor)).status);
        }finally{executions.release(execution);identities.endRequest();}
    }
    @Test void requestMemoIsFencedImmutableAndNeverCrossesThreadsOrRequests()throws Exception{
        identities.beginRequest();
        try{
            store.owned(actor,chat);ContextTrace.begin();clearInvocations(db);
            try{
                for(int i=0;i<5;i++)store.owned(actor,chat);verifyNoInteractions(db);
                assertFalse(ContextTrace.counts().containsKey("identity_redis_read"));assertEquals(5L,ContextTrace.counts().get("identity_request_hit"));
                assertThrows(UnsupportedOperationException.class,()->store.user(actor).put("disabled",true));
            }finally{ContextTrace.clear();}
            try(var pool=Executors.newSingleThreadExecutor()){
                assertEquals(1L,pool.submit(()->{ContextTrace.begin();try{store.user(actor);return ContextTrace.counts().get("identity_redis_read");}finally{ContextTrace.clear();}}).get());
            }
            new TransactionTemplate(manager).executeWithoutResult(tx->{db.update("UPDATE app_users SET name='Temporary' WHERE id=?",actor);assertEquals("Temporary",store.user(actor).get("name"));tx.setRollbackOnly();});
            assertEquals("Alice",store.user(actor).get("name"));
            db.update("UPDATE app_chats SET revision=revision+1 WHERE id=?",chat);assertEquals(2,store.number(store.owned(actor,chat),"revision"));
            db.update("UPDATE app_users SET disabled=TRUE WHERE id=?",actor);assertEquals(403,assertThrows(ApiException.class,()->store.owned(actor,chat)).status);
            db.update("UPDATE app_users SET disabled=FALSE WHERE id=?",actor);store.user(actor);
        }finally{identities.endRequest();}
        ContextTrace.begin();
        try{store.user(actor);assertEquals(1L,ContextTrace.counts().get("identity_redis_read"));}finally{ContextTrace.clear();}
    }
    @SuppressWarnings({"rawtypes","unchecked"}) private void save(org.springframework.session.Session session){((SessionRepository)sessions).save(session);}
    private class Browser {
        CookieManager cookies=new CookieManager(null,CookiePolicy.ACCEPT_ALL);
        HttpClient client=HttpClient.newBuilder().cookieHandler(cookies).build();
        HttpResponse<String> call(String method,String path,boolean csrf)throws Exception{
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
            if(csrf)cookies.getCookieStore().getCookies().stream().filter(c->c.getName().equals("csrf-token")).findFirst().ifPresent(c->request.header("x-csrf-token",c.getValue()));
            return client.send(request.method(method,HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
        }
        String cookie(){return cookies.getCookieStore().getCookies().stream().filter(c->c.getName().equals("JAVAQA_SESSION")).findFirst().orElseThrow().getValue();}
    }
    @Test void realHttpLoginRotationCsrfLogoutAndDisabledRevocation()throws Exception{
        var browser=new Browser();assertEquals(200,browser.call("GET","/api/session",false).statusCode());
        assertEquals(200,browser.call("POST","/api/auth/dev-login",true).statusCode());String old=browser.cookie();
        assertTrue(browser.call("GET","/api/session",false).body().contains("dev-user"));
        assertEquals(403,browser.call("DELETE","/api/session",false).statusCode());
        assertEquals(200,browser.call("POST","/api/auth/dev-login",true).statusCode());assertNotEquals(old,browser.cookie());
        var replay=new Browser();replay.cookies.getCookieStore().add(URI.create("http://127.0.0.1:"+port),new HttpCookie("JAVAQA_SESSION",old));
        assertFalse(replay.call("GET","/api/session",false).body().contains("dev-user"));
        db.update("UPDATE app_users SET disabled=TRUE WHERE id=?","dev-user");
        try{assertFalse(browser.call("GET","/api/session",false).body().contains("dev-user"));}
        finally{db.update("UPDATE app_users SET disabled=FALSE WHERE id=?","dev-user");}
        assertEquals(200,browser.call("POST","/api/auth/dev-login",true).statusCode());
        assertEquals(200,browser.call("DELETE","/api/session",true).statusCode());assertFalse(browser.call("GET","/api/session",false).body().contains("dev-user"));
    }
    @Test void profiledHttpRequestIncludesEntrySessionAndControllerStages()throws Exception{
        var browser=new Browser();browser.call("GET","/api/session",false);assertEquals(200,browser.call("POST","/api/auth/dev-login",true).statusCode());
        String owned="profile-"+UUID.randomUUID();db.update("INSERT INTO app_chats(id,owner_id,title,created_at,updated_at) VALUES(?,'dev-user','Profile',0,0)",owned);
        String csrf=browser.cookies.getCookieStore().getCookies().stream().filter(c->c.getName().equals("csrf-token")).findFirst().orElseThrow().getValue();
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/performance/context")).header("Content-Type","application/json").header("x-csrf-token",csrf)
            .POST(HttpRequest.BodyPublishers.ofString("{\"chat_id\":\""+owned+"\",\"weight_mode\":\"fast\"}")).build();
        var response=browser.client.send(request,HttpResponse.BodyHandlers.ofString());assertEquals(200,response.statusCode());
        if(Boolean.getBoolean("javaqa.context.diagnostics")){
            var body=store.json.read(response.body());assertTrue(body.path("diagnostics_id").asText().matches("[a-f0-9-]{36}"));
            assertTrue(body.path("diagnostics_ms").has("http_before.session_findById"));assertTrue(body.path("diagnostics_ms").has("context.session_findById"));
        }
    }
    @Test @EnabledIfSystemProperty(named="identity.redis.container",matches="javaqa-identity-20261103-redis")
    void redisOutageRejectsSessionsAndRestartCannotReviveOldProfiles()throws Exception{
        var browser=new Browser();browser.call("GET","/api/session",false);assertEquals(200,browser.call("POST","/api/auth/dev-login",true).statusCode());
        var session=sessions.createSession();session.setAttribute("actorId",actor);save(session);
        var held=new MockHttpSession(null,session.getId());held.setAttribute("actorId",actor);String execution=UUID.randomUUID().toString();
        executions.registerProbe(execution,actor,chat,1,"token",held);store.user(actor);
        Set<String> keys=redis.keys(NAMESPACE+":profiles:*");assertNotNull(keys);
        var old=new HashMap<String,String>();for(String key:keys)old.put(key,redis.opsForValue().get(key));
        String container=System.getProperty("identity.redis.container");
        try{
            assertEquals(0,new ProcessBuilder("docker","stop",container).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor());
            assertEquals(503,browser.call("GET","/api/session",false).statusCode());
            assertEquals(503,assertThrows(ApiException.class,()->executions.check(execution,"token",actor)).status);
            // Metadata has an authoritative SQL fallback; login sessions deliberately do not.
            assertEquals("Alice",store.user(actor).get("name"));
        }finally{
            assertEquals(0,new ProcessBuilder("docker","start",container).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor());
            for(int i=0;i<40;i++){try{redis.hasKey("ready");break;}catch(RuntimeException unavailable){Thread.sleep(100);}}
            executions.release(execution);
        }
        old.forEach((key,value)->redis.opsForValue().set(key,value,java.time.Duration.ofSeconds(60)));
        clearInvocations(db);store.user(actor);verify(db).queryForList("SELECT * FROM app_users WHERE id=?",actor);
        assertFalse(browser.call("GET","/api/session",false).body().contains("dev-user"));
    }
}
