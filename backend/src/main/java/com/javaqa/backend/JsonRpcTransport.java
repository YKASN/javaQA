package com.javaqa.backend;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.Function;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.*;
import org.apache.hc.core5.util.*;

/** JSON RPC only. Never replay a POST whose execution state is unknown. */
final class JsonRpcTransport implements AutoCloseable {
    record Reply(int statusCode,String body) {}
    private final ScheduledExecutorService deadlines;
    private final CloseableHttpClient http;
    JsonRpcTransport(ScheduledExecutorService deadlines){
        this.deadlines=deadlines;
        var connections=PoolingHttpClientConnectionManagerBuilder.create().setMaxConnTotal(32).setMaxConnPerRoute(32)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5))
                .setTimeToLive(TimeValue.ofSeconds(30)).setValidateAfterInactivity(TimeValue.ofSeconds(1)).build()).build();
        http=HttpClients.custom().setConnectionManager(connections).disableAutomaticRetries().disableRedirectHandling()
            // Uvicorn's normal idle timeout is five seconds. Retire our idle sockets earlier.
            .setKeepAliveStrategy((response,context)->TimeValue.ofSeconds(2))
            .evictExpiredConnections().evictIdleConnections(TimeValue.ofSeconds(2)).build();
    }
    Reply exchange(HttpRequest original,String body,long deadline,Function<Runnable,AutoCloseable> register)throws IOException {
        long remaining=deadline-System.currentTimeMillis();
        if(remaining<=0)throw new ApiException(504,"request_deadline_exceeded");
        if(Thread.currentThread().isInterrupted())throw new ApiException(503,"python_request_interrupted");
        var request=new HttpUriRequestBase(original.method(),original.uri());
        original.headers().map().forEach((name,values)->values.forEach(value->request.addHeader(name,value)));
        if(body!=null)request.setEntity(new StringEntity(body,ContentType.APPLICATION_JSON));
        request.setConfig(RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofMilliseconds(remaining))
            .setResponseTimeout(Timeout.ofMilliseconds(remaining)).build());
        var timer=deadlines.schedule(request::cancel,remaining,TimeUnit.MILLISECONDS);
        AutoCloseable cancellation=null;
        try{
            cancellation=register.apply(request::cancel);
            return http.execute(request,response->{
                String value=response.getEntity()==null?"":new String(response.getEntity().getContent().readAllBytes(),StandardCharsets.UTF_8);
                if(System.currentTimeMillis()>=deadline)throw new ApiException(504,"request_deadline_exceeded");
                return new Reply(response.getCode(),value);
            });
        }finally{
            timer.cancel(false);
            if(cancellation!=null)try{cancellation.close();}catch(Exception ignored){}
        }
    }
    @Override public void close(){try{http.close();}catch(IOException ignored){}}
}
