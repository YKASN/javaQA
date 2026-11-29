package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Run in a separate fork with virtualThreadScheduler parallelism/maxPoolSize=1. */
class JsonRpcVirtualThreadTest {
    @Test void waitingForPythonMustLeaveTheCarrierAvailableForJavaCallbacks()throws Exception{
        var received=new CountDownLatch(1);var release=new CountDownLatch(1);var pulse=new CountDownLatch(1);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var provider=Executors.newCachedThreadPool(Thread.ofPlatform().daemon(true).factory());server.setExecutor(provider);
        server.createContext("/json",e->{e.getRequestBody().readAllBytes();received.countDown();
            try{release.await(4,TimeUnit.SECONDS);}catch(InterruptedException ignored){}
            e.sendResponseHeaders(200,2);e.getResponseBody().write("{}".getBytes());e.close();});server.start();
        var props=mock(BackendProperties.class);when(props.pythonUrl()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
        when(props.agentApiKey()).thenReturn("a".repeat(32));when(props.agentInternalToken()).thenReturn("i".repeat(32));
        var client=new PythonClient(props,new Json(new ObjectMapper()),new RpcTelemetry());var result=new CompletableFuture<Void>();
        try{
            Thread.startVirtualThread(()->{try{client.json("POST","/json","alice",Map.of(),null,null,System.currentTimeMillis()+5000);result.complete(null);}catch(Throwable e){result.completeExceptionally(e);}});
            assertThat(received.await(2,TimeUnit.SECONDS)).isTrue();
            Thread.startVirtualThread(pulse::countDown);
            assertThat(pulse.await(500,TimeUnit.MILLISECONDS)).as("unrelated callback virtual thread can run while RPC waits").isTrue();
        }finally{release.countDown();try{result.get(3,TimeUnit.SECONDS);}finally{client.close();server.stop(0);provider.shutdownNow();}}
    }
}
