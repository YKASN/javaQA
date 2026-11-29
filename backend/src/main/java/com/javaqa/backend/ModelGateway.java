package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.resilience4j.bulkhead.*;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.timelimiter.*;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.*;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.*;
import org.springframework.stereotype.Service;

/** Per-HTTP-attempt authority. No retries, unbounded queues, arbitrary destinations or source grants. */
@Service
class ModelGateway {
    static final int MAX_BODY=262144,MAX_REPLY=2097152;
    record Reply(int status,String contentType,byte[] body,long retryMs) {}
    private final ModelGuardSettings s;private final ModelQuotaLedger ledger;private final ExecutionRegistry executions;
    private final BackendProperties properties;private final Json json;
    private final ThreadPoolExecutor workers;
    private final ScheduledThreadPoolExecutor control;
    private final PoolingHttpClientConnectionManager connections;
    private final CloseableHttpClient http;
    private final Bulkhead bulkhead;
    private final ConcurrentHashMap<String,CircuitBreaker> breakers=new ConcurrentHashMap<>();
    private final AtomicInteger active=new AtomicInteger(),peak=new AtomicInteger();
    private final LongAdder dispatched=new LongAdder(),timeouts=new LongAdder(),cancelled=new LongAdder();
    private final AtomicLong cooldownUntil=new AtomicLong();
    ModelGateway(ModelGuardSettings s,ModelQuotaLedger ledger,ExecutionRegistry executions,BackendProperties properties,Json json){
        this.s=s;this.ledger=ledger;this.executions=executions;this.properties=properties;this.json=json;
        workers=new ThreadPoolExecutor(s.workers,s.workers,30,TimeUnit.SECONDS,new SynchronousQueue<>(),
            Thread.ofPlatform().daemon(true).name("model-provider-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
        control=new ScheduledThreadPoolExecutor(2,Thread.ofPlatform().daemon(true).name("model-control-",0).factory());
        control.setRemoveOnCancelPolicy(true);
        connections=PoolingHttpClientConnectionManagerBuilder.create().setMaxConnTotal(s.workers).setMaxConnPerRoute(s.workers)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(2))
                .setSocketTimeout(Timeout.ofMilliseconds(s.idleMs)).build()).build();
        http=HttpClients.custom().setConnectionManager(connections).disableAutomaticRetries().disableRedirectHandling()
            .setDefaultRequestConfig(RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofMilliseconds(100))
                .setResponseTimeout(Timeout.ofMilliseconds(s.idleMs)).build()).build();
        bulkhead=Bulkhead.of("model-provider",BulkheadConfig.custom().maxConcurrentCalls(s.workers).maxWaitDuration(Duration.ZERO).build());
    }
    boolean enabled(){return s.enabled;}
    private CircuitBreaker breaker(String model,boolean thinking){return breakers.computeIfAbsent(model+(thinking?":thinking":":fast"),key->CircuitBreaker.of("provider-"+Json.hash(key).substring(0,12),
        CircuitBreakerConfig.custom().slidingWindowSize(s.windowCalls).minimumNumberOfCalls(s.minCalls).failureRateThreshold(50)
            .slowCallRateThreshold(50).slowCallDurationThreshold(Duration.ofMillis(thinking?s.thinkingSlowMs:s.slowMs)).waitDurationInOpenState(Duration.ofMillis(s.openMs))
            .permittedNumberOfCallsInHalfOpenState(2).maxWaitDurationInHalfOpenState(Duration.ofMillis((thinking?s.thinkingAttemptMs:s.attemptMs)*2L)).build()));}
    Reply exchange(String actor,String execution,String token,String attempt,ObjectNode payload){
        if(!s.enabled)throw new ApiException(503,"model_gateway_disabled");
        if(properties.performanceTestEnabled() && !s.simulator)throw new ApiException(403,"real_model_calls_disabled_in_performance_profile");
        if(s.simulator && (!properties.performanceTestEnabled() || !executions.isProbe(execution)))throw new ApiException(403,"simulated_chat_persistence_forbidden");
        String model=Json.required(payload,"model",200);
        if(!s.models.contains(model))throw new ApiException(422,"model_not_allowed");
        if(!payload.path("messages").isArray() || payload.path("messages").isEmpty() || payload.path("messages").size()>200)
            throw new ApiException(422,"invalid_model_messages");
        for(JsonNode message:payload.path("messages")){
            if(!Set.of("role","content","tool_calls","tool_call_id","name").containsAll(fieldNames(message)))throw new ApiException(422,"unsupported_message_fields");
            if(message.hasNonNull("content") && !message.path("content").isTextual())throw new ApiException(422,"unsupported_token_accounting_modality");
        }
        if(!Set.of("model","messages","temperature","max_tokens","max_completion_tokens","stream","stream_options","tools","tool_choice","response_format","enable_thinking","reasoning_effort","top_p").containsAll(fieldNames(payload)))
            throw new ApiException(422,"unsupported_model_fields");
        if(payload.has("max_tokens") && payload.has("max_completion_tokens"))throw new ApiException(422,"ambiguous_output_budget");
        String outputKey=payload.has("max_completion_tokens")?"max_completion_tokens":"max_tokens";
        JsonNode output=payload.path(outputKey);
        if(!output.isIntegralNumber() || !output.canConvertToInt() || output.asInt()<1 || output.asInt()>s.maxOutput)
            throw new ApiException(422,"invalid_output_budget");
        if((payload.path("enable_thinking").asBoolean() || payload.has("reasoning_effort")) && !s.outputIncludesReasoning)
            throw new ApiException(422,"reasoning_budget_not_configured");
        if(payload.path("stream").asBoolean())payload.set("stream_options",json.object().put("include_usage",true));
        byte[] raw=json.write(payload).getBytes(StandardCharsets.UTF_8);
        // Explicit byte-BPE model contract only. Covers all serialized text, tools and fixed special-token overhead.
        long budget=raw.length+512L+payload.path("messages").size()*32L+payload.path("tools").size()*64L+output.asInt();
        return execute(actor,execution,token,attempt,model,raw,budget);
    }
    JsonNode simulation(String actor,String execution,String token,ObjectNode payload){
        if(!s.enabled || !s.simulator || !properties.performanceTestEnabled() || !executions.isProbe(execution) || !s.models.contains("simulator"))
            throw new ApiException(403,"invalid_simulated_model_context");
        byte[] raw=json.write(payload).getBytes(StandardCharsets.UTF_8);
        Reply reply=execute(actor,execution,token,Json.id(),"simulator",raw,raw.length+512L+s.maxOutput);
        if(reply.status()!=200)throw new ApiException(reply.status()==429?429:503,"simulator_request_failed");
        return json.read(new String(reply.body(),StandardCharsets.UTF_8));
    }
    private static Set<String> fieldNames(JsonNode node){Set<String> fields=new HashSet<>();node.fieldNames().forEachRemaining(fields::add);return fields;}
    private Reply execute(String actor,String execution,String token,String attempt,String model,byte[] raw,long budget){
        if(raw.length>MAX_BODY)throw new ApiException(413,"model_payload_too_large");
        if(!attempt.matches("[A-Za-z0-9_-]{1,100}"))throw new ApiException(422,"invalid_model_attempt");
        long deadline=executions.deadline(execution,token,actor);
        boolean thinking=Set.of("thinking","auto").contains(Objects.toString(executions.mode(execution),"fast"));
        long wait=Math.min(thinking?s.thinkingAttemptMs:s.attemptMs,deadline-System.currentTimeMillis());
        if(wait<=0)throw new ApiException(504,"request_deadline_exceeded");
        if(System.nanoTime()<cooldownUntil.get())throw new ModelGuardException(429,"provider_rate_limited",(cooldownUntil.get()-System.nanoTime())/1_000_000);
        CircuitBreaker cb=breaker(model,thinking);
        // OPEN -> HALF_OPEN is advanced by tryAcquirePermission; pre-rejecting OPEN prevents recovery.
        if(cb.getState()==CircuitBreaker.State.FORCED_OPEN)
            throw new ModelGuardException(503,"model_circuit_open",s.openMs);
        AtomicReference<HttpPost> transport=new AtomicReference<>();AtomicBoolean stop=new AtomicBoolean();
        Runnable abort=()->{stop.set(true);HttpPost post=transport.get();if(post!=null)post.cancel();};
        long hardDeadline=System.nanoTime()+wait*1_000_000;
        FutureTask<Reply> task=new FutureTask<>(()->perform(actor,execution,token,attempt,model,raw,budget,cb,transport,stop,hardDeadline,thinking));
        try{workers.execute(task);}catch(RejectedExecutionException full){throw new ModelGuardException(429,"model_provider_capacity",100);}
        // Cancellation closes the transport. Interrupting its worker can interrupt Redis finalization instead.
        var timer=TimeLimiter.of(TimeLimiterConfig.custom().timeoutDuration(Duration.ofMillis(wait)).cancelRunningFuture(false).build());
        try{return timer.executeFutureSupplier(()->task);}
        catch(TimeoutException error){timeouts.increment();abort.run();task.cancel(false);throw new ApiException(504,"model_attempt_timeout");}
        catch(InterruptedException error){abort.run();task.cancel(false);Thread.currentThread().interrupt();throw new ApiException(503,"model_request_interrupted");}
        catch(Exception error){
            abort.run();Throwable cause=error instanceof ExecutionException?error.getCause():error;
            if(cause instanceof ApiException api){if(api.status==504)timeouts.increment();throw api;}
            if(System.nanoTime()>=hardDeadline){timeouts.increment();throw new ApiException(504,"model_attempt_timeout");}
            throw new ApiException(503,"model_provider_unavailable");
        }
    }
    private Reply perform(String actor,String execution,String token,String attempt,String model,byte[] raw,long budget,CircuitBreaker cb,
            AtomicReference<HttpPost> transport,AtomicBoolean stop,long deadline,boolean thinking)throws Exception{
        if(!bulkhead.tryAcquirePermission())throw new ModelGuardException(429,"model_provider_capacity",100);
        int count=active.incrementAndGet();peak.accumulateAndGet(count,Math::max);
        ModelQuotaLedger.Reservation reservation=null;boolean committed=false,sent=false,recorded=false,permission=false,restoreInterrupt=false;
        ScheduledFuture<?> cancellation=null;AutoCloseable executionCancellation=null;long started=0;
        try{
            check(actor,execution,token,stop,deadline);
            if(!cb.tryAcquirePermission())throw new ModelGuardException(503,"model_circuit_open",s.openMs);
            permission=true;
            reservation=ledger.reserve(actor,execution,model,attempt,Json.hash(raw),budget,thinking?s.thinkingMaxAttempts:s.maxAttempts);
            check(actor,execution,token,stop,deadline);
            HttpPost post=new HttpPost(s.providerUrl);transport.set(post);
            post.setConfig(RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofMilliseconds(100))
                .setResponseTimeout(Timeout.ofMilliseconds(thinking?s.thinkingIdleMs:s.idleMs)).build());
            post.setHeader("Authorization","Bearer "+s.providerKey);post.setHeader("Content-Type","application/json");
            post.setEntity(new ByteArrayEntity(raw,ContentType.APPLICATION_JSON));
            Runnable cancelTransport=()->{stop.set(true);post.cancel();cancelled.increment();};
            executionCancellation=executions.onCancel(execution,token,actor,cancelTransport);
            cancellation=control.schedule(cancelTransport,Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
            check(actor,execution,token,stop,deadline);
            ledger.dispatch(reservation);
            committed=true;
            check(actor,execution,token,stop,deadline);
            dispatched.increment();started=System.nanoTime();
            sent=true;
            Reply reply=http.execute(post,response->{
                byte[] body;
                try(var input=response.getEntity()==null?InputStream.nullInputStream():response.getEntity().getContent();var output=new ByteArrayOutputStream()){
                    byte[] buffer=new byte[8192];int n;
                    while((n=input.read(buffer))!=-1){
                        if(output.size()+n>MAX_REPLY)throw new IOException("model_response_too_large");
                        if(stop.get() || System.nanoTime()>=deadline)throw new IOException("model_attempt_cancelled");
                        output.write(buffer,0,n);
                    }
                    body=output.toByteArray();
                }
                long retry=1000;
                var header=response.getFirstHeader("Retry-After");
                if(header!=null){try{retry=Math.max(1,Math.min(60,Long.parseLong(header.getValue())))*1000;}catch(NumberFormatException ignored){}}
                return new Reply(response.getCode(),response.getEntity()==null?"application/json":Objects.toString(response.getEntity().getContentType(),"application/json"),body,retry);
            });
            // Attribute slow calls to provider I/O, not local usage parsing or quota settlement.
            long providerNanos=System.nanoTime()-started;
            if(reply.status()==429){cooldownUntil.accumulateAndGet(System.nanoTime()+reply.retryMs()*1_000_000,Math::max);cb.releasePermission();recorded=true;throw new ModelGuardException(429,"provider_rate_limited",reply.retryMs());}
            if(reply.status()>=500)throw new IOException("model_provider_5xx");
            if(reply.status()!=200){cb.releasePermission();recorded=true;throw new ApiException(502,"model_provider_rejected");}
            Long usage=usage(reply);
            if(usage==null)ledger.unknown(reservation);else ledger.settle(reservation,usage);
            cb.onSuccess(providerNanos,TimeUnit.NANOSECONDS);recorded=true;
            check(actor,execution,token,stop,deadline);
            return reply;
        }catch(Exception error){
            restoreInterrupt=Thread.interrupted();
            Exception reported=error;
            if(reservation!=null){
                try{if(committed)ledger.unknown(reservation);else ledger.cancel(reservation);}catch(RuntimeException uncertain){/* Remains held, never an automatic refund. */}
            }
            if(permission && !recorded){
                boolean dependencyFailure=sent && (!(error instanceof ApiException api) || api.status==504);
                try{executions.check(execution,token,actor);}
                catch(ApiException revoked){dependencyFailure=false;reported=revoked;}
                catch(RuntimeException authorityUnavailable){dependencyFailure=false;reported=new ApiException(503,"execution_authority_unavailable");}
                if(dependencyFailure)cb.onError(System.nanoTime()-started,TimeUnit.NANOSECONDS,error);
                else cb.releasePermission();
            }
            throw reported;
        }finally{
            if(cancellation!=null)cancellation.cancel(false);
            if(executionCancellation!=null)try{executionCancellation.close();}catch(Exception ignored){}
            HttpPost post=transport.get();if(post!=null)post.cancel();
            active.decrementAndGet();bulkhead.onComplete();
            if(restoreInterrupt)Thread.currentThread().interrupt();
        }
    }
    private void check(String actor,String execution,String token,AtomicBoolean stop,long deadline){
        if(stop.get() || Thread.currentThread().isInterrupted() || System.nanoTime()>=deadline)throw new ApiException(504,"model_attempt_timeout");
        executions.check(execution,token,actor);
    }
    private Long usage(Reply reply){
        String body=new String(reply.body(),StandardCharsets.UTF_8);JsonNode usage=null;
        try{
            if(reply.contentType().startsWith("text/event-stream")){
                for(String line:body.split("\n"))if(line.startsWith("data:")){
                    String data=line.substring(5).trim();if(!data.equals("[DONE]")){JsonNode event=json.read(data);if(event.path("usage").isObject())usage=event.path("usage");}
                }
            }else usage=json.read(body).path("usage");
            if(usage!=null && usage.path("total_tokens").isIntegralNumber() && usage.path("total_tokens").canConvertToLong()){
                long value=usage.path("total_tokens").asLong();if(value>=0 && value<=100000000)return value;
            }
        }catch(RuntimeException malformed){/* Unknown usage stays reserved. */}
        return null;
    }
    Map<String,Object> snapshot(){
        Map<String,Object> states=new TreeMap<>();breakers.forEach((k,v)->states.put(k,Map.of("state",v.getState().name(),"failed",v.getMetrics().getNumberOfFailedCalls(),"slow",v.getMetrics().getNumberOfSlowCalls())));
        var c=connections.getTotalStats();
        return Map.of("enabled",s.enabled,"active",active.get(),"peak",peak.get(),"workers",s.workers,"queued",workers.getQueue().size(),
            "dispatched",dispatched.sum(),"timeouts",timeouts.sum(),"cancel_signals",cancelled.sum(),"breakers",states,
            "connections",Map.of("leased",c.getLeased(),"pending",c.getPending(),"available",c.getAvailable(),"max",c.getMax()));
    }
    @PreDestroy void close()throws IOException{
        workers.shutdown();control.shutdownNow();http.close(org.apache.hc.core5.io.CloseMode.IMMEDIATE);
        try{if(!workers.awaitTermination(5,TimeUnit.SECONDS))workers.shutdownNow();}
        catch(InterruptedException error){workers.shutdownNow();Thread.currentThread().interrupt();}
    }
}
