package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.lettuce.core.*;
import io.lettuce.core.api.StatefulRedisConnection;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real isolated Redis/AOF and real HTTP sockets; no external model or application database. */
@EnabledIfEnvironmentVariable(named="JAVAQA_REDIS_TESTS",matches="true")
class ModelGuardRedisTest {
    static final String IMAGE="redis@sha256:858f009f9709ce576febc734aa78b8f6d624b82571f9ddb6bda4377c833b3499";
    static String container;static int port;static RedisClient client;static StatefulRedisConnection<String,String> redis;
    ModelGuardSettings settings;ModelQuotaLedger ledger;ModelGateway gateway;HttpServer provider;
    MockEnvironment env;AtomicReference<String> mode=new AtomicReference<>("normal");AtomicInteger calls=new AtomicInteger();
    ExecutionRegistry executions=mock(ExecutionRegistry.class);BackendProperties props=mock(BackendProperties.class);
    Json json=new Json(new ObjectMapper());
    static String docker(String...args)throws Exception{
        var command=new ArrayList<>(List.of("docker"));command.addAll(List.of(args));
        Process process=new ProcessBuilder(command).redirectErrorStream(true).start();
        if(!process.waitFor(30,TimeUnit.SECONDS)){process.destroyForcibly();throw new IllegalStateException("docker_timeout");}
        String result=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim();
        if(process.exitValue()!=0)throw new IllegalStateException(result);return result;
    }
    @BeforeAll static void start()throws Exception{
        container="javaqa-modelguard-test-"+UUID.randomUUID().toString().substring(0,8);
        try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
        docker("run","-d","--name",container,"--label","io.javaqa.model-quota=true","-p","127.0.0.1:"+port+":6379",IMAGE,
            "redis-server","--appendonly","yes","--appendfsync",System.getenv().getOrDefault("JAVAQA_QUOTA_TEST_FSYNC","everysec"),"--maxmemory-policy","noeviction","--aof-load-truncated","no");
        client=RedisClient.create("redis://127.0.0.1:"+port);client.setDefaultTimeout(Duration.ofSeconds(2));
        waitForRedis();
    }
    static void waitForRedis()throws Exception{
        for(int i=0;i<50;i++){try{redis=client.connect();if(redis.sync().ping().equals("PONG"))return;}catch(RuntimeException ignored){}Thread.sleep(100);}
        throw new IllegalStateException("redis_start_timeout");
    }
    @org.junit.jupiter.api.extension.RegisterExtension final org.junit.jupiter.api.extension.TestWatcher diagnostics=new org.junit.jupiter.api.extension.TestWatcher(){
        @Override public void testFailed(org.junit.jupiter.api.extension.ExtensionContext context,Throwable failure){
            try{
                var values=new TreeMap<String,Object>();values.put("test",context.getRequiredTestMethod().getName());
                if(ledger!=null)values.put("ledger",ledger.snapshot());
                values.put("appendfsync",redis.sync().configGet("appendfsync").get("appendfsync"));
                for(String row:redis.sync().info("persistence").split("\\r?\\n")){
                    int colon=row.indexOf(':');if(colon>0 && Set.of("aof_last_write_status","aof_delayed_fsync","aof_pending_bio_fsync","rdb_last_bgsave_status","aof_last_bgrewrite_status").contains(row.substring(0,colon)))
                        values.put(row.substring(0,colon),row.substring(colon+1).trim());
                }
                System.err.println("MODEL_QUOTA_FAILURE_DIAGNOSTICS "+json.write(values));
            }catch(Exception unavailable){System.err.println("MODEL_QUOTA_FAILURE_DIAGNOSTICS "+unavailable.getClass().getSimpleName());}
        }
    };
    @AfterAll static void finish()throws Exception{if(redis!=null)redis.close();if(client!=null)client.shutdown();if(container!=null)docker("rm","-f",container);}
    @BeforeEach void setup()throws Exception{
        provider=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);provider.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        provider.createContext("/",exchange->{
            calls.incrementAndGet();byte[] requestBody=exchange.getRequestBody().readAllBytes();
            try{
                if(mode.get().equals("slow"))Thread.sleep(3000);
                if(mode.get().equals("delayed"))Thread.sleep(650);
                String body=mode.get().equals("missing")?"{\"choices\":[]}":"{\"choices\":[],\"usage\":{\"total_tokens\":30}}";
                if(mode.get().equals("wire"))body="{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"controlled\"}}],\"usage\":{\"total_tokens\":30}}";
                if(mode.get().equals("sse") || mode.get().equals("wire") && json.mapper.readTree(requestBody).path("stream").asBoolean()){exchange.getResponseHeaders().set("Content-Type","text/event-stream");body="data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: {\"usage\":{\"total_tokens\":30}}\n\ndata: [DONE]\n\n";}
                else exchange.getResponseHeaders().set("Content-Type","application/json");
                byte[] data=body.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(mode.get().equals("fail")?503:mode.get().equals("limited")?429:200,data.length);exchange.getResponseBody().write(data);
            }catch(Exception ignored){}finally{exchange.close();}
        });provider.start();
        env=new MockEnvironment();
        env.setProperty("javaqa.model-admission.enabled","true");
        Map.ofEntries(Map.entry("enabled","true"),Map.entry("redis-port",""+port),Map.entry("namespace","test:"+UUID.randomUUID()+":"),
            Map.entry("provider-url","http://127.0.0.1:"+provider.getAddress().getPort()+"/chat/completions"),
            Map.entry("models","simulator,other"),Map.entry("gateway-token","g".repeat(32)),Map.entry("token-accounting","byte-bpe-upper-bound"),
            Map.entry("simulator","true"),Map.entry("rpm","10000"),Map.entry("model-rpm","10000"),Map.entry("user-rpm","10000"),
            Map.entry("tpm","10000000"),Map.entry("model-tpm","10000000"),Map.entry("user-tpm","10000000"),
            Map.entry("recovery-ms","0"),Map.entry("attempt-ms","200"),Map.entry("idle-ms","500"),Map.entry("minimum-calls","2"),
            Map.entry("window-calls","2"),Map.entry("open-ms","1500"),Map.entry("slow-ms","100"),Map.entry("max-attempts","8"),Map.entry("workers","2"))
            .forEach((k,v)->env.setProperty("javaqa.model-guard."+k,v));
        when(executions.deadline(anyString(),anyString(),anyString())).thenAnswer(c->System.currentTimeMillis()+5000);
        when(executions.isProbe(anyString())).thenReturn(true);when(props.performanceTestEnabled()).thenReturn(true);
    }
    void build(){settings=new ModelGuardSettings(env);ledger=new ModelQuotaLedger(settings);}
    void gateway(){build();gateway=new ModelGateway(settings,ledger,executions,props,json);}
    @AfterEach void cleanup()throws Exception{if(gateway!=null)gateway.close();if(ledger!=null)ledger.close();provider.stop(0);}
    ModelQuotaLedger.Reservation reserve(String actor,String model,String id,long amount){return ledger.reserve(actor,"exec-"+id,model,id,"payload",amount);}
    @Test void concurrentReservationsCannotOversellAndAllDimensionsMoveTogether()throws Exception{
        env.setProperty("javaqa.model-guard.rpm","3");build();
        AtomicInteger accepted=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(12)){
            var tasks=new ArrayList<Future<?>>();for(int i=0;i<24;i++){String id="a"+i;tasks.add(pool.submit(()->{try{reserve(id,"simulator",id,100);accepted.incrementAndGet();}catch(ApiException expected){assertThat(expected.status).isEqualTo(429);}}));}
            for(var task:tasks)task.get();
        }
        assertThat(accepted.get()).isEqualTo(3);
        assertThat(redis.sync().zcard(settings.namespace+"account:"+Json.hash(settings.account)+":rpm")).isEqualTo(3);
    }
    @Test void failedModelDimensionDoesNotDeductAnotherActor(){
        env.setProperty("javaqa.model-guard.model-rpm","1");build();reserve("alice","simulator","a",100);
        assertThatThrownBy(()->reserve("bob","simulator","b",100)).isInstanceOf(ApiException.class).hasMessage("model_rpm_exhausted");
        assertThat(redis.sync().get(settings.namespace+"actor:"+Json.hash(settings.account)+":"+Json.hash("bob")+":total")).isNull();
    }
    @Test void settlementAndCancelAreIdempotentAndUnknownRemainsHeld(){
        build();var r=reserve("alice","simulator","a",100);ledger.dispatch(r);ledger.settle(r,30);ledger.settle(r,30);
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("30");
        var unknown=reserve("alice","simulator","b",100);ledger.dispatch(unknown);ledger.unknown(unknown);
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("130");
        var cancelled=reserve("alice","simulator","c",100);ledger.cancel(cancelled);ledger.cancel(cancelled);
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("130");
        assertThatThrownBy(()->ledger.cancel(unknown)).isInstanceOf(ApiException.class);
    }
    @Test void duplicateAttemptCannotSendAgainAndChangedPayloadConflicts(){
        build();reserve("alice","simulator","a",100);
        assertThatThrownBy(()->reserve("alice","simulator","a",100)).hasMessage("model_attempt_already_recorded");
        assertThatThrownBy(()->ledger.reserve("alice","exec-a","simulator","a","different",100)).hasMessage("model_attempt_conflict");
    }
    @Test void tokenWeightsExpireWithoutLeavingTheirTotalBehind(){
        build();var r=reserve("alice","simulator","a",100);ledger.dispatch(r);ledger.settle(r,30);
        for(int b=2;b<r.keys().size()-1;b+=4){redis.sync().zadd(r.keys().get(b+1),System.currentTimeMillis()-1000,"a");}
        var next=reserve("alice","simulator","b",20);assertThat(redis.sync().get(next.keys().get(5))).isEqualTo("20");
    }
    @Test void ingressWindowPreservesDistinctSameMillisecondRequests(){
        env.setProperty("javaqa.model-guard.user-second","2");build();ledger.ingress("alice","chat");ledger.ingress("alice","chat");
        assertThatThrownBy(()->ledger.ingress("alice","chat")).hasMessage("request_rate_limited");
        assertThat(redis.sync().zcard(settings.namespace+"rate:global:second")).isEqualTo(2);
    }
    @Test void malformedLedgerKeyFailsClosed(){
        build();String key=settings.namespace+"account:"+Json.hash(settings.account)+":rpm";redis.sync().set(key,"bad-type");
        assertThatThrownBy(()->reserve("alice","simulator","a",100)).hasMessage("quota_ledger_uncertain");
    }
    @Test void lateUsageCanSettleUnknownExactlyOnce(){
        build();var r=reserve("alice","simulator","a",100);ledger.dispatch(r);ledger.unknown(r);ledger.settle(r,40);ledger.settle(r,40);
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("40");
    }
    @Test void successfulHttpAndSseUsageSettleThroughRealSockets(){
        env.setProperty("javaqa.model-guard.attempt-ms","2000");gateway();
        assertThat(call("a").status()).isEqualTo(200);mode.set("sse");assertThat(call("b").contentType()).startsWith("text/event-stream");
        assertThat(ledger.snapshot()).containsEntry("settled",2L);assertThat(gateway.snapshot()).containsEntry("active",0);
    }
    ModelGateway.Reply call(String id){var p=json.object().put("model","simulator").put("max_tokens",100);
        p.set("messages",json.array().add(json.object().put("role","user").put("content","Question")));
        return gateway.exchange("alice","exec-"+id,"token",id,p);}
    @Test void hardTimeoutClosesTransportAndKeepsUnknownQuota()throws Exception{
        env.setProperty("javaqa.model-guard.attempt-ms","800");env.setProperty("javaqa.model-guard.idle-ms","5000");
        gateway();ledger.ingress("warmup","chat");mode.set("slow");long started=System.nanoTime();
        assertThatThrownBy(()->call("a")).isInstanceOf(ApiException.class).satisfies(error->assertThat(((ApiException)error).status).isEqualTo(504));
        assertThat(calls.get()).isEqualTo(1);
        for(int i=0;i<100 && ((Integer)gateway.snapshot().get("active"))>0;i++)Thread.sleep(20);
        assertThat((System.nanoTime()-started)/1e9).isLessThan(2);assertThat(gateway.snapshot()).containsEntry("active",0);
        assertThat(((Number)ledger.snapshot().get("unknown")).longValue()).isEqualTo(1);
    }
    @Test void realDependencyFailuresOpenBreakerButLocalQuotaDoesNot(){
        env.setProperty("javaqa.model-guard.attempt-ms","2000");gateway();mode.set("fail");
        assertThatThrownBy(()->call("a")).isInstanceOf(ApiException.class);assertThatThrownBy(()->call("b")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->call("c")).hasMessage("model_circuit_open");assertThat(calls.get()).isEqualTo(2);
    }
    @Test void noUsageNeverMeansZeroConsumption(){
        env.setProperty("javaqa.model-guard.attempt-ms","2000");gateway();mode.set("missing");call("a");
        assertThat(ledger.snapshot()).containsEntry("unknown",1L).containsEntry("settled",0L);
    }
    @Test void slowQuotaSettlementDoesNotOpenAHealthyProviderCircuit()throws Exception{
        env.setProperty("javaqa.model-guard.attempt-ms","3000");
        env.setProperty("javaqa.model-guard.slow-ms","500");build();
        ledger=spy(ledger);
        doAnswer(invocation->{Thread.sleep(650);return invocation.callRealMethod();})
            .when(ledger).settle(any(ModelQuotaLedger.Reservation.class),anyLong());
        gateway=new ModelGateway(settings,ledger,executions,props,json);
        ledger.ingress("warmup","chat");
        assertThat(call("local-slow-a").status()).isEqualTo(200);
        assertThat(call("local-slow-b").status()).isEqualTo(200);
        var state=json.node(gateway.snapshot()).path("breakers").path("simulator:fast");
        assertThat(state.path("slow").asInt()).isZero();
        assertThat(state.path("state").asText()).isEqualTo("CLOSED");
    }
    @Test void genuinelySlowProviderResponsesStillOpenTheCircuit(){
        env.setProperty("javaqa.model-guard.attempt-ms","3000");
        env.setProperty("javaqa.model-guard.idle-ms","5000");
        env.setProperty("javaqa.model-guard.slow-ms","500");gateway();ledger.ingress("warmup","chat");mode.set("delayed");
        assertThat(call("provider-slow-a").status()).isEqualTo(200);
        assertThat(call("provider-slow-b").status()).isEqualTo(200);
        var state=json.node(gateway.snapshot()).path("breakers").path("simulator:fast");
        assertThat(state.path("slow").asInt()).isEqualTo(2);
        assertThat(state.path("state").asText()).isEqualTo("OPEN");
        assertThatThrownBy(()->call("provider-slow-c")).hasMessage("model_circuit_open");
        assertThat(calls.get()).isEqualTo(2);
    }
    @Test void circuitAllowsLimitedProbesAndRecoversAfterTheOpenWindow()throws Exception{
        env.setProperty("javaqa.model-guard.attempt-ms","2000");env.setProperty("javaqa.model-guard.open-ms","100");gateway();mode.set("fail");
        assertThatThrownBy(()->call("a")).isInstanceOf(ApiException.class);assertThatThrownBy(()->call("b")).isInstanceOf(ApiException.class);
        assertThat(json.node(gateway.snapshot()).path("breakers").path("simulator:fast").path("state").asText()).isEqualTo("OPEN");
        mode.set("normal");Thread.sleep(150);
        assertThat(call("c").status()).isEqualTo(200);assertThat(call("d").status()).isEqualTo(200);
        assertThat(json.node(gateway.snapshot()).path("breakers").path("simulator:fast").path("state").asText()).isEqualTo("CLOSED");
        assertThat(calls.get()).isEqualTo(4);
    }
    @Test void invalidModelAndMultimodalPayloadFailBeforeHttp(){
        gateway();var p=json.object().put("model","not-allowed").put("max_tokens",100);
        assertThatThrownBy(()->gateway.exchange("alice","exec","token","a",p)).hasMessage("model_not_allowed");
        p.put("model","simulator");p.set("messages",json.array().add(json.object().set("content",json.array())));
        assertThatThrownBy(()->gateway.exchange("alice","exec","token","b",p)).hasMessage("unsupported_token_accounting_modality");
        assertThat(calls.get()).isZero();
    }
    @Test void redisRestartRestoresReservationsAndDoesNotDoubleRefund()throws Exception{
        build();var r=reserve("alice","simulator","a",100);ledger.dispatch(r);ledger.unknown(r);ledger.close();ledger=null;
        redis.close();docker("restart",container);waitForRedis();
        ledger=new ModelQuotaLedger(settings);
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("100");ledger.settle(r,40);ledger.settle(r,40);
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("40");
    }
    @Test void recoveryGuardPreventsColdStartFromBeingFreshQuota()throws Exception{
        env.setProperty("javaqa.model-guard.recovery-ms","150");build();
        assertThatThrownBy(()->ledger.ingress("alice","chat")).hasMessage("quota_recovering");
        Thread.sleep(200);ledger.ingress("alice","chat");
    }
    @Test void unsafePersistenceOrEvictionConfigurationIsRejected(){
        redis.sync().configSet("maxmemory-policy","allkeys-lru");
        try{build();assertThatThrownBy(()->reserve("alice","simulator","a",10)).hasMessage("quota_persistence_unhealthy");}
        finally{redis.sync().configSet("maxmemory-policy","noeviction");}
    }
    @Test void unknownQuotaCannotBeReusedUntilTrustedUsageArrives(){
        env.setProperty("javaqa.model-guard.tpm","300");build();
        var first=reserve("alice","simulator","a",200);ledger.dispatch(first);ledger.unknown(first);
        assertThatThrownBy(()->reserve("alice","simulator","b",200)).hasMessage("model_tokens_exhausted");
        ledger.settle(first,40);reserve("alice","simulator","c",200);
    }
    @Test void redisCommandTimeoutIsObservableAndDoesNotRefundUnknown()throws Exception{
        env.setProperty("javaqa.model-guard.tpm","100");build();ledger.ingress("warmup","chat");
        var pending=reserve("alice","simulator","held",100);ledger.dispatch(pending);ledger.unknown(pending);
        redis.sync().clientPause(500);
        assertThatThrownBy(()->ledger.ingress("during-pause","chat")).isInstanceOf(ApiException.class)
            .satisfies(error->assertThat(((ApiException)error).status).isEqualTo(503));
        assertThat(((Number)ledger.snapshot().get("redis_failures")).longValue()).isPositive();
        assertThat(ledger.snapshot().get("last_error_type").toString()).isNotBlank();
        Thread.sleep(700);ledger.ingress("after-pause","chat");
        assertThat(redis.sync().get(pending.keys().get(5))).isEqualTo("100");
        assertThatThrownBy(()->reserve("alice","simulator","after",1)).hasMessage("model_tokens_exhausted");
    }
    @Test void provider429DoesNotTripTheFailureBreaker(){
        env.setProperty("javaqa.model-guard.attempt-ms","2000");gateway();mode.set("limited");
        assertThatThrownBy(()->call("a")).hasMessage("provider_rate_limited");
        assertThatThrownBy(()->call("b")).hasMessage("provider_rate_limited");
        assertThatThrownBy(()->call("c")).hasMessage("provider_rate_limited");assertThat(calls.get()).isEqualTo(1);
    }
    @Test void expiredCompletedDimensionsHaveTtlButNewPendingWorkPersistsThem(){
        build();var r=reserve("alice","simulator","a",100);ledger.dispatch(r);ledger.settle(r,30);
        assertThat(redis.sync().pttl(r.keys().get(5))).isPositive();
        var pending=reserve("alice","simulator","b",100);
        assertThat(redis.sync().pttl(r.keys().get(5))).isEqualTo(-1);
        ledger.dispatch(pending);ledger.unknown(pending);
        assertThat(redis.sync().pttl(r.keys().get(5))).isEqualTo(-1);
    }
    @Test void explicitVerifiedReconciliationRestoresNoMoreThanTheRecordedDifference(){
        build();var r=reserve("alice","simulator","a",100);ledger.dispatch(r);ledger.unknown(r);
        ledger.reconcile("a",40,r.fingerprint());ledger.reconcile("a",40,r.fingerprint());
        assertThat(redis.sync().get(r.keys().get(5))).isEqualTo("40");
        assertThat(redis.sync().get(r.keys().getFirst())).contains("verified_provider_usage");
        assertThatThrownBy(()->ledger.reconcile("a",20,r.fingerprint())).hasMessage("quota_already_settled_differently");
    }
    @Test void realExecutionActorAndSessionBindingRejectBeforeAnyModelHttp(){
        build();Store store=mock(Store.class);var registry=new ExecutionRegistry(store);
        var session=new org.springframework.mock.web.MockHttpSession();session.setAttribute("actorId","alice");
        registry.registerProbe("real-exec","alice","chat",1,"secret",session);
        gateway=new ModelGateway(settings,ledger,registry,props,json);
        var payload=json.object().put("model","simulator").put("max_tokens",100);
        payload.set("messages",json.array().add(json.object().put("role","user").put("content","Question")));
        assertThatThrownBy(()->gateway.exchange("bob","real-exec","secret","a",payload)).hasMessage("execution_expired");
        session.invalidate();
        assertThatThrownBy(()->gateway.exchange("alice","real-exec","secret","b",payload)).hasMessage("session_expired");
        assertThat(calls.get()).isZero();
    }
    @Test void deletingTheEpochCannotSilentlyRefillQuota(){
        build();var first=reserve("alice","simulator","a",100);redis.sync().del(settings.namespace+"meta:epoch");
        assertThatThrownBy(()->reserve("alice","simulator","b",100)).isInstanceOf(ApiException.class)
            .satisfies(error->assertThat(((ApiException)error).status).isEqualTo(503));
        assertThat(redis.sync().get(first.keys().get(5))).isEqualTo("100");
        assertThat(redis.sync().exists(settings.namespace+"meta:epoch")).isZero();
    }
    @Test void sessionCancellationClosesTheActualTransportWithoutPollingSql()throws Exception{
        env.setProperty("javaqa.model-guard.attempt-ms","5000");build();
        Store store=mock(Store.class);var row=Map.<String,Object>of("revision",1);
        when(store.owned("alice","chat")).thenReturn(row);when(store.number(row,"revision")).thenReturn(1);
        var registry=new ExecutionRegistry(store);var session=new org.springframework.mock.web.MockHttpSession();session.setAttribute("actorId","alice");
        registry.registerProbe("exec-a","alice","chat",1,"token",session);
        gateway=new ModelGateway(settings,ledger,registry,props,json);ledger.ingress("warmup","chat");mode.set("slow");
        try(var pool=Executors.newSingleThreadExecutor()){
            Future<?> request=pool.submit(()->call("a"));
            for(int i=0;i<200 && calls.get()==0;i++)Thread.sleep(5);
            assertThat(calls.get()).isEqualTo(1);
            long start=System.nanoTime();session.invalidate();registry.cancelSession(session);
            assertThatThrownBy(()->request.get(2,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .satisfies(error->assertThat(((ApiException)error.getCause()).status).isEqualTo(401));
            for(int i=0;i<100 && (Integer)gateway.snapshot().get("active")>0;i++)Thread.sleep(10);
            assertThat(gateway.snapshot()).containsEntry("active",0);assertThat((System.nanoTime()-start)/1e9).isLessThan(2);
            assertThat(ledger.snapshot()).containsEntry("unknown",1L);
            assertThat(json.node(gateway.snapshot()).path("breakers").path("simulator:fast").path("failed").asInt()).isZero();
        }
    }
    @Test void fullConfiguredProviderBudgetRejectsExcessAndDrains()throws Exception{
        env.setProperty("javaqa.model-guard.workers","32");env.setProperty("javaqa.model-guard.attempt-ms","1500");
        env.setProperty("javaqa.model-guard.minimum-calls","100");env.setProperty("javaqa.model-guard.window-calls","100");
        gateway();ledger.ingress("warmup","chat");mode.set("slow");var start=new CountDownLatch(1);var rejected=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(40)){
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<40;i++){String id="burst-"+i;tasks.add(pool.submit(()->{
                try{start.await();call(id);}catch(ApiException e){if(e.getMessage().equals("model_provider_capacity"))rejected.incrementAndGet();}
                catch(InterruptedException e){Thread.currentThread().interrupt();}
            }));}
            start.countDown();for(var task:tasks)task.get(10,TimeUnit.SECONDS);
        }
        for(int i=0;i<200 && (Integer)gateway.snapshot().get("active")>0;i++)Thread.sleep(10);
        assertThat(rejected.get()).isGreaterThanOrEqualTo(8);
        assertThat((Integer)gateway.snapshot().get("peak")).isLessThanOrEqualTo(32);
        assertThat(gateway.snapshot()).containsEntry("active",0).containsEntry("queued",0);
    }
    @Test void executorHasNoWaitingQueueAndNeverExceedsItsWorkers()throws Exception{
        env.setProperty("javaqa.model-guard.attempt-ms","1500");gateway();ledger.ingress("warmup","chat");mode.set("slow");
        try(var pool=Executors.newFixedThreadPool(2)){
            Future<?> a=pool.submit(()->{try{call("a");}catch(ApiException expected){}});
            Future<?> b=pool.submit(()->{try{call("b");}catch(ApiException expected){}});
            for(int i=0;i<100 && ((Integer)gateway.snapshot().get("active"))<2;i++)Thread.sleep(5);
            assertThatThrownBy(()->call("c")).hasMessage("model_provider_capacity");
            assertThat(gateway.snapshot()).containsEntry("peak",2).containsEntry("queued",0);
            a.get();b.get();
        }
    }
    @Test void pythonTransportCrossesRealSecuredJavaHttpForChatAndSse()throws Exception{
        mode.set("wire");env.setProperty("javaqa.model-guard.attempt-ms","5000");
        var args=new ArrayList<String>();
        for(var entry:Map.ofEntries(Map.entry("server.port","0"),Map.entry("server.address","127.0.0.1"),
            Map.entry("spring.datasource.url","jdbc:h2:mem:guard-wire;DB_CLOSE_DELAY=-1"),
            Map.entry("javaqa.internal-token","b".repeat(32)),Map.entry("javaqa.model-admission.enabled","true"),
            Map.entry("javaqa.performance-test-enabled","true")).entrySet())args.add("--"+entry.getKey()+"="+entry.getValue());
        for(String key:List.of("enabled","redis-port","namespace","provider-url","models","gateway-token","token-accounting","simulator","rpm","model-rpm","user-rpm","tpm","model-tpm","user-tpm","recovery-ms","attempt-ms","idle-ms","max-attempts"))
            args.add("--javaqa.model-guard."+key+"="+env.getProperty("javaqa.model-guard."+key));
        try(var app=new org.springframework.boot.builder.SpringApplicationBuilder(BackendApplication.class).run(args.toArray(String[]::new))){
            var store=app.getBean(Store.class);
            store.db.update("INSERT INTO app_users(id,username,name,email,role,disabled) VALUES('wire','wire','Wire','wire@example.invalid','user',FALSE)");
            var chat=app.getBean(ChatService.class).create("wire",json.object().put("input","Question"),false);
            var session=new org.springframework.mock.web.MockHttpSession();session.setAttribute("actorId","wire");
            app.getBean(ExecutionRegistry.class).registerProbe("wire-exec","wire",chat.path("id").asText(),store.number(store.owned("wire",chat.path("id").asText()),"revision"),"wire-secret",session);
            String code="""
                import time
                from agent.api.model_actor import MODEL_ACTOR
                from agent.service.backend_authority import EXECUTION_SCOPE
                from retrieval.reranker import RERANK_DEADLINE
                from agent.llm.llm_client import LLMClient
                MODEL_ACTOR.set('wire'); EXECUTION_SCOPE.set(('wire-exec','wire-secret'))
                RERANK_DEADLINE.set(time.monotonic()+20)
                model=LLMClient(model='simulator',fallback_models=(),attempts_per_model=1)
                assert model.chat([{'role':'user','content':'Question'}],max_tokens=100)['content']=='controlled'
                assert ''.join(d['content'] for d in model.stream_chat([{'role':'user','content':'Question'}],max_tokens=100))=='ok'
                model.close(); print('python-java-chat-and-sse-pass')
                """;
            var root=java.nio.file.Path.of(System.getProperty("user.dir")).getParent();
            String executable=System.getenv().getOrDefault("JAVAQA_TEST_PYTHON",root.resolve(System.getProperty("os.name").startsWith("Windows")?".venv/Scripts/python.exe":".venv/bin/python").toString());
            var process=new ProcessBuilder(executable,"-c",code).directory(root.resolve("agent").toFile()).redirectErrorStream(true);
            var environment=process.environment();environment.put("PYTHONPATH",String.join(java.io.File.pathSeparator,root.resolve("agent").toString(),root.resolve("toolset").toString()));
            environment.put("BACKEND_BASE_URL","http://127.0.0.1:"+app.getEnvironment().getProperty("local.server.port"));
            environment.put("BACKEND_INTERNAL_TOKEN","b".repeat(32));environment.put("MODEL_GATEWAY_TOKEN","g".repeat(32));
            environment.put("MODEL_GATEWAY_ENABLED","true");environment.put("PERFORMANCE_TEST_ENABLED","false");environment.put("LLM_API_BASE","https://provider.invalid/v1");
            Process child=process.start();assertThat(child.waitFor(40,TimeUnit.SECONDS)).isTrue();
            String output=new String(child.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
            if(child.exitValue()!=0)System.err.println("MODEL_GATEWAY_WIRE_FAILURE_DIAGNOSTICS "+json.write(app.getBean(ModelQuotaLedger.class).snapshot()));
            assertThat(child.exitValue()).withFailMessage(output).isZero();assertThat(output).contains("python-java-chat-and-sse-pass");
            assertThat(calls.get()).isEqualTo(2);
            assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_messages WHERE role='assistant'",Long.class)).isZero();
        }
    }
}
