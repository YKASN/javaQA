package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.stereotype.Component;

/** Bounded dimensions only; no actor/query/source/URL/exception messages. */
@Component
class RpcTelemetry {
    private final LongAdder calls=new LongAdder(),completed=new LongAdder(),elapsed=new LongAdder();
    private final AtomicInteger active=new AtomicInteger(),peak=new AtomicInteger();
    private final Map<String,LongAdder> outcomes;
    RpcTelemetry(){
        Map<String,LongAdder> values=new LinkedHashMap<>();
        for(String key:List.of("success","upstream_4xx","upstream_5xx","io_timeout","io_connect","io_eof_or_reset","io_other","interrupted","contract_or_other"))values.put(key,new LongAdder());
        outcomes=Collections.unmodifiableMap(values);
    }
    long begin(){calls.increment();peak.accumulateAndGet(active.incrementAndGet(),Math::max);return System.nanoTime();}
    void end(long start,String outcome){elapsed.add(System.nanoTime()-start);outcomes.get(outcome).increment();completed.increment();active.decrementAndGet();}
    static String io(java.io.IOException error){
        if(error instanceof java.net.http.HttpTimeoutException || error instanceof java.net.SocketTimeoutException)return "io_timeout";
        if(error instanceof java.net.ConnectException)return "io_connect";
        for(Throwable cause=error;cause!=null;cause=cause.getCause())if(cause instanceof java.io.EOFException || cause instanceof java.net.SocketException
            || cause instanceof org.apache.hc.core5.http.ConnectionClosedException || cause instanceof org.apache.hc.core5.http.NoHttpResponseException)return "io_eof_or_reset";
        return "io_other";
    }
    Map<String,Object> snapshot(){
        Map<String,Long> counts=new LinkedHashMap<>();outcomes.forEach((key,value)->counts.put(key,value.sum()));
        long done=completed.sum();return Map.of("calls",calls.sum(),"completed",done,"active",active.get(),"active_peak",peak.get(),"mean_ms",done==0?0:elapsed.sum()/1_000_000.0/done,"outcomes",counts);
    }
}
