package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class JsonRpcTransportTest {
    HttpServer server;ExecutorService workers;PythonClient client;RpcTelemetry telemetry;
    @BeforeEach void setup()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        workers=Executors.newCachedThreadPool(Thread.ofPlatform().daemon(true).factory());server.setExecutor(workers);server.start();
        var props=mock(BackendProperties.class);when(props.pythonUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
        when(props.agentApiKey()).thenReturn("a".repeat(32));when(props.agentInternalToken()).thenReturn("i".repeat(32));
        telemetry=new RpcTelemetry();client=new PythonClient(props,new Json(new ObjectMapper()),telemetry);
    }
    @AfterEach void close(){client.close();server.stop(0);workers.shutdownNow();}
    @Test void retiresIdleSocketsBeforeFiveSecondServerExpiryAndPreservesBoundHeaders()throws Exception{
        var ports=new ArrayList<Integer>();var deadlines=new ArrayList<String>();
        server.createContext("/json",e->{
            synchronized(ports){ports.add(e.getRemoteAddress().getPort());deadlines.add(e.getRequestHeaders().getFirst("X-Request-Deadline-Ms"));}
            assertThat(e.getRequestHeaders().getFirst("X-User-ID")).isEqualTo("alice");
            assertThat(e.getRequestHeaders().getFirst("X-Backend-Execution-ID")).isEqualTo("execution");
            assertThat(e.getRequestHeaders().getFirst("X-Backend-Execution-Token")).isEqualTo("execution-token");
            assertThat(e.getRequestHeaders().getFirst("X-Agent-Internal-Token")).isEqualTo("i".repeat(32));
            e.getRequestBody().readAllBytes();e.sendResponseHeaders(200,2);e.getResponseBody().write("{}".getBytes());e.close();
        });
        long deadline=System.currentTimeMillis()+10000;
        client.json("POST","/json","alice",Map.of("input","one"),"execution","execution-token",deadline);
        Thread.sleep(2250);
        client.json("POST","/json","alice",Map.of("input","two"),"execution","execution-token",deadline);
        assertThat(ports).hasSize(2);assertThat(ports.get(0)).isNotEqualTo(ports.get(1));
        assertThat(deadlines).containsExactly(Long.toString(deadline),Long.toString(deadline));
        assertThat(client.pendingDeadlineTimers()).isZero();
    }
    @Test void truncatedResponseFailsWithoutReplayingThePost(){
        var calls=new AtomicInteger();server.createContext("/partial",e->{
            calls.incrementAndGet();e.getRequestBody().readAllBytes();e.sendResponseHeaders(200,100);
            try{e.getResponseBody().write("{\"a\":1}".getBytes(StandardCharsets.UTF_8));}finally{e.close();}
        });
        assertThatThrownBy(()->client.json("POST","/partial","alice",Map.of("input","once"))).hasMessage("python_service_unavailable");
        assertThat(calls).hasValue(1);assertThat(client.pendingDeadlineTimers()).isZero();
        assertThat(telemetry.snapshot()).containsEntry("active",0).containsEntry("completed",1L);
        assertThat(((Map<?,?>)telemetry.snapshot().get("outcomes")).get("io_eof_or_reset")).isEqualTo(1L);
    }
    @Test void absoluteDeadlineCancelsStalledHeadersAndReleasesTheConnection(){
        server.createContext("/slow",e->{e.getRequestBody().readAllBytes();try{Thread.sleep(2500);}catch(InterruptedException ignored){}finally{e.close();}});
        long start=System.nanoTime();
        assertThatThrownBy(()->client.json("POST","/slow","alice",Map.of(),null,null,System.currentTimeMillis()+200))
            .isInstanceOf(ApiException.class).hasMessage("request_deadline_exceeded");
        assertThat((System.nanoTime()-start)/1e9).isLessThan(1.5);
        assertThat(client.pendingDeadlineTimers()).isZero();assertThat(telemetry.snapshot()).containsEntry("active",0);
    }
    @Test void absoluteDeadlineAlsoCutsOffAStalledResponseBody(){
        server.createContext("/body",e->{e.getRequestBody().readAllBytes();e.sendResponseHeaders(200,100);
            try{e.getResponseBody().write('{');e.getResponseBody().flush();Thread.sleep(2500);}catch(InterruptedException ignored){}finally{e.close();}});
        long start=System.nanoTime();
        assertThatThrownBy(()->client.json("POST","/body","alice",Map.of(),null,null,System.currentTimeMillis()+200))
            .hasMessage("request_deadline_exceeded");
        assertThat((System.nanoTime()-start)/1e9).isLessThan(1.5);assertThat(client.pendingDeadlineTimers()).isZero();
    }
    @Test void revokedExecutionCancelsJsonReadAndDetachesItsListener()throws Exception{
        var readStarted=new CountDownLatch(1);var listener=new AtomicReference<Runnable>();var revoked=new AtomicBoolean();var detached=new AtomicInteger();
        server.createContext("/cancel",e->{e.getRequestBody().readAllBytes();readStarted.countDown();try{Thread.sleep(2500);}catch(InterruptedException ignored){}finally{e.close();}});
        var executions=mock(ExecutionRegistry.class);
        when(executions.onCancel(anyString(),anyString(),anyString(),any())).thenAnswer(c->{listener.set(c.getArgument(3));return (AutoCloseable)detached::incrementAndGet;});
        doAnswer(c->{if(revoked.get())throw new ApiException(409,"execution_cancelled");return null;}).when(executions).check(anyString(),anyString(),anyString());
        org.springframework.test.util.ReflectionTestUtils.setField(client,"executions",executions);
        try(var worker=Executors.newSingleThreadExecutor()){
            var result=worker.submit(()->client.json("POST","/cancel","alice",Map.of(),"exec","token",System.currentTimeMillis()+5000));
            assertThat(readStarted.await(1,TimeUnit.SECONDS)).isTrue();revoked.set(true);listener.get().run();
            assertThatThrownBy(()->result.get(1,TimeUnit.SECONDS)).cause().hasMessage("execution_cancelled");
            assertThat(detached).hasValue(1);assertThat(client.pendingDeadlineTimers()).isZero();
        }
    }
    @Test void redirectsAreRejectedWithoutSendingBoundCredentialsToAnotherPath(){
        var followed=new AtomicInteger();server.createContext("/redirect",e->{e.getRequestBody().readAllBytes();e.getResponseHeaders().set("Location","/target");e.sendResponseHeaders(307,-1);e.close();});
        server.createContext("/target",e->{followed.incrementAndGet();e.close();});
        assertThatThrownBy(()->client.json("POST","/redirect","alice",Map.of())).isInstanceOf(RuntimeException.class);
        assertThat(followed).hasValue(0);
    }
}
