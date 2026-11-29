package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PythonClientCancellationTest {
    HttpServer server;ExecutorService provider;
    PythonClient client;ExecutionRegistry executions;AtomicReference<Runnable> cancel;AtomicBoolean revoked;
    AtomicInteger detached;Json json=new Json(new ObjectMapper());
    @BeforeEach void setup()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        provider=Executors.newCachedThreadPool(Thread.ofPlatform().daemon(true).factory());server.setExecutor(provider);
        server.createContext("/",exchange->{
            exchange.getRequestBody().readAllBytes();exchange.getResponseHeaders().set("Content-Type","text/event-stream");
            exchange.sendResponseHeaders(200,0);
            try{exchange.getResponseBody().write("event: progress\ndata: {}\n\n".getBytes(StandardCharsets.UTF_8));exchange.getResponseBody().flush();Thread.sleep(3000);}
            catch(Exception ignored){}finally{exchange.close();}
        });server.start();
        BackendProperties props=mock(BackendProperties.class);when(props.pythonUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
        when(props.agentApiKey()).thenReturn("a".repeat(32));when(props.agentInternalToken()).thenReturn("i".repeat(32));
        executions=mock(ExecutionRegistry.class);cancel=new AtomicReference<>();revoked=new AtomicBoolean();detached=new AtomicInteger();
        when(executions.onCancel(anyString(),anyString(),anyString(),any())).thenAnswer(c->{cancel.set(c.getArgument(3));return (AutoCloseable)detached::incrementAndGet;});
        doAnswer(c->{if(revoked.get())throw new ApiException(409,"execution_cancelled");return null;}).when(executions).check(anyString(),anyString(),anyString());
        var env=new MockEnvironment().withProperty("javaqa.model-admission.enabled","true");
        java.util.Map.ofEntries(java.util.Map.entry("enabled","true"),java.util.Map.entry("simulator","true"),
            java.util.Map.entry("provider-url","http://127.0.0.1:"+server.getAddress().getPort()),java.util.Map.entry("gateway-token","g".repeat(32)),
            java.util.Map.entry("models","controlled"),java.util.Map.entry("token-accounting","byte-bpe-upper-bound"),
            java.util.Map.entry("rpm","100"),java.util.Map.entry("model-rpm","100"),java.util.Map.entry("user-rpm","100"),
            java.util.Map.entry("tpm","10000"),java.util.Map.entry("model-tpm","10000"),java.util.Map.entry("user-tpm","10000"))
            .forEach((k,v)->env.setProperty("javaqa.model-guard."+k,v));
        client=new PythonClient(props,json,new RpcTelemetry(),new ModelGuardSettings(env),executions);
    }
    @AfterEach void cleanup(){if(client!=null)client.close();server.stop(0);provider.shutdownNow();}
    @Test void cancellationClosesBlockedPythonStreamAndDetachesItsDeadline()throws Exception{
        try(var worker=Executors.newSingleThreadExecutor()){
            Future<?> task=worker.submit(()->{try{client.chat("alice",json.object(),"exec","token",System.currentTimeMillis()+5000,(e,d)->{});}catch(java.io.IOException e){throw new RuntimeException(e);}});
            for(int i=0;i<200 && cancel.get()==null;i++)Thread.sleep(5);
            assertThat(cancel.get()).isNotNull();revoked.set(true);cancel.get().run();
            assertThatThrownBy(()->task.get(2,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .satisfies(error->assertThat(((ApiException)error.getCause()).status).isEqualTo(409));
            assertThat(client.pendingDeadlineTimers()).isZero();assertThat(detached.get()).isEqualTo(1);
        }
    }
    @Test void hardDeadlineCutsOffAStreamThatNeverFinishes()throws Exception{
        long start=System.nanoTime();
        assertThatThrownBy(()->client.chat("alice",json.object(),"exec","token",System.currentTimeMillis()+500,(e,d)->{}))
            .isInstanceOf(ApiException.class).hasMessage("request_deadline_exceeded");
        assertThat((System.nanoTime()-start)/1e9).isLessThan(2);
        for(int i=0;i<150 && (client.pendingDeadlineTimers()>0 || detached.get()==0);i++)Thread.sleep(10);
        assertThat(client.pendingDeadlineTimers()).isZero();assertThat(detached.get()).isEqualTo(1);
    }
    @Test void virtualCallerDoesNotParseBlockedSseOnItsCarrier()throws Exception{
        var platform=new AtomicBoolean();var result=new CompletableFuture<Void>();
        Thread.startVirtualThread(()->{
            try{client.chat("alice",json.object(),"exec","token",System.currentTimeMillis()+5000,(e,d)->platform.set(!Thread.currentThread().isVirtual()));result.complete(null);}
            catch(Exception error){result.completeExceptionally(error);}
        });
        for(int i=0;i<200 && !platform.get();i++)Thread.sleep(5);
        assertThat(platform.get()).isTrue();revoked.set(true);cancel.get().run();
        assertThatThrownBy(()->result.get(2,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
    }
}
