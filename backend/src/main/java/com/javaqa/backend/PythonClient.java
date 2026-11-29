package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.Set;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
class PythonClient {
    private boolean gatewayRequired;
    private ExecutionRegistry executions;
    private final java.util.concurrent.ScheduledThreadPoolExecutor deadlines=new java.util.concurrent.ScheduledThreadPoolExecutor(2,
        Thread.ofPlatform().daemon(true).name("python-rpc-deadline-",0).factory());
    private final java.util.concurrent.ThreadPoolExecutor streamWorkers=new java.util.concurrent.ThreadPoolExecutor(32,32,30,
        java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.SynchronousQueue<>(),
        Thread.ofPlatform().daemon(true).name("python-model-rpc-",0).factory(),new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    final BackendProperties properties;
    final Json json;
    private final RpcTelemetry telemetry;
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final JsonRpcTransport jsonRpc=new JsonRpcTransport(deadlines);
    PythonClient(BackendProperties properties,Json json,RpcTelemetry telemetry){
        this.properties=properties;this.json=json;this.telemetry=telemetry;
        deadlines.setRemoveOnCancelPolicy(true);
        URI uri=URI.create(properties.pythonUrl());
        if(!java.util.List.of("http","https").contains(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getRawQuery()!=null)
            throw new IllegalArgumentException("invalid_python_service_url");
    }
    @org.springframework.beans.factory.annotation.Autowired
    PythonClient(BackendProperties properties,Json json,RpcTelemetry telemetry,ModelGuardSettings guard,ExecutionRegistry executions){this(properties,json,telemetry);gatewayRequired=guard.enabled;this.executions=executions;}
    HttpRequest.Builder request(String path,String actor) {
        if(properties.agentApiKey().isBlank() || properties.agentInternalToken().length()<32)throw new ApiException(503,"python_credentials_not_configured");
        var builder=HttpRequest.newBuilder(URI.create(properties.pythonUrl().replaceAll("/$","")+path))
            .timeout(Duration.ofSeconds(180)).header("X-Request-Deadline-Ms",Long.toString(System.currentTimeMillis()+180000)).header("Authorization","Bearer "+properties.agentApiKey())
            .header("X-Agent-Internal-Token",properties.agentInternalToken());
        if(actor!=null)builder.header("X-User-ID",actor);
        if(gatewayRequired)builder.header("X-Model-Gateway-Required","true");
        return builder;
    }
    JsonNode json(String method,String path,String actor,Object body){return json(method,path,actor,body,null,null);}
    JsonNode json(String method,String path,String actor,Object body,String execution,String token){
        return json(method,path,actor,body,execution,token,System.currentTimeMillis()+180000);
    }
    JsonNode json(String method,String path,String actor,Object body,String execution,String token,long deadline){
        long remaining=deadline-System.currentTimeMillis();
        if(remaining<=0)throw new ApiException(504,"request_deadline_exceeded");
        var builder=request(path,actor).header("Content-Type","application/json");
        builder.setHeader("X-Request-Deadline-Ms",Long.toString(deadline)).timeout(Duration.ofMillis(remaining));
        if(execution!=null)builder.header("X-Backend-Execution-ID",execution).header("X-Backend-Execution-Token",token);
        String raw=body==null?null:json.write(body);
        builder.method(method,raw==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(raw));
        long start=telemetry.begin();String outcome="contract_or_other";
        try {
            var response=jsonRpc.exchange(builder.build(),raw,deadline,cancel->
                executions!=null && execution!=null?executions.onCancel(execution,token,actor,cancel):()->{});
            outcome=response.statusCode()>=500?"upstream_5xx":response.statusCode()>=400?"upstream_4xx":"contract_or_other";
            if(response.statusCode()==429
                && response.body().length()<=4096
                && Set.of("tool_capacity_exhausted","embedding_capacity_exhausted").contains(json.read(response.body()).path("detail").asText()))
                throw new ApiException(429,json.read(response.body()).path("detail").asText());
            check(response.statusCode());JsonNode value=json.read(response.body());outcome="success";
            return value;
        }catch(ApiException error){if(error.status==504)outcome="io_timeout";throw error;}
        catch(IOException error){
            if(executions!=null && execution!=null)try{executions.check(execution,token,actor);}catch(ApiException revoked){outcome="interrupted";throw revoked;}
            if(Thread.currentThread().isInterrupted()){outcome="interrupted";throw new ApiException(503,"python_request_interrupted");}
            if(System.currentTimeMillis()>=deadline){outcome="io_timeout";throw new ApiException(504,"request_deadline_exceeded");}
            outcome=RpcTelemetry.io(error);throw new ApiException(503,"python_service_unavailable");
        }
        finally{telemetry.end(start,outcome);}
    }
    JsonNode parse(String attachment,String filename,String mime,byte[] raw){
        var builder=request("/api/internal/files/parse",null).header("Content-Type",mime)
            .header("X-Attachment-ID",attachment).header("X-Filename-B64",java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(filename.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .POST(HttpRequest.BodyPublishers.ofByteArray(raw));
        try {var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());check(response.statusCode());return json.read(response.body());}
        catch(ApiException error){throw error;}catch(InterruptedException error){Thread.currentThread().interrupt();throw new ApiException(503,"parser_interrupted");}
        catch(IOException error){throw new ApiException(503,"parser_unavailable");}
    }
    interface EventConsumer { void accept(String name,JsonNode data) throws IOException; }
    byte[] preview(String attachment,String filename,String mime,byte[] raw,int page){
        var builder=request("/api/internal/files/preview?page="+page,null).header("Content-Type",mime)
            .header("X-Attachment-ID",attachment).header("X-Filename-B64",java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(filename.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .POST(HttpRequest.BodyPublishers.ofByteArray(raw));
        try{var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());check(response.statusCode());return response.body();}
        catch(ApiException error){throw error;}catch(InterruptedException error){Thread.currentThread().interrupt();throw new ApiException(503,"preview_interrupted");}
        catch(IOException error){throw new ApiException(503,"preview_unavailable");}
    }
    void chat(String actor,Object body,String execution,String token,long deadline,EventConsumer consumer)throws IOException {
        if(!gatewayRequired){chatBlocking(actor,body,execution,token,deadline,consumer);return;}
        long remaining=deadline-System.currentTimeMillis();if(remaining<=0)throw new ApiException(504,"request_deadline_exceeded");
        // Blocking SSE parsing must not pin servlet virtual-thread carriers needed by reverse Java callbacks.
        var task=new java.util.concurrent.FutureTask<Void>(()->{chatBlocking(actor,body,execution,token,deadline,consumer);return null;});
        try{streamWorkers.execute(task);}catch(java.util.concurrent.RejectedExecutionException full){throw new ModelGuardException(429,"python_rpc_capacity",100);}
        try{task.get(remaining,java.util.concurrent.TimeUnit.MILLISECONDS);}
        catch(java.util.concurrent.TimeoutException error){task.cancel(true);throw new ApiException(504,"request_deadline_exceeded");}
        catch(InterruptedException error){task.cancel(true);Thread.currentThread().interrupt();throw new ApiException(503,"python_request_interrupted");}
        catch(java.util.concurrent.ExecutionException error){
            if(error.getCause() instanceof ApiException api)throw api;
            if(error.getCause() instanceof IOException io)throw io;
            throw new ApiException(503,"python_service_unavailable");
        }
    }
    private void chatBlocking(String actor,Object body,String execution,String token,long deadline,EventConsumer consumer)throws IOException {
        long remaining=deadline-System.currentTimeMillis();
        if(remaining<=0)throw new ApiException(504,"request_deadline_exceeded");
        var builder=request("/api/internal/chat/retrieval/stream",actor)
            .setHeader("X-Request-Deadline-Ms",Long.toString(deadline)).timeout(Duration.ofMillis(remaining))
            .header("Content-Type","application/json")
            .header("X-Backend-Execution-ID",execution).header("X-Backend-Execution-Token",token)
            .POST(HttpRequest.BodyPublishers.ofString(json.write(body)));
        long start=telemetry.begin();String outcome="contract_or_other";
        try {
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
            outcome=response.statusCode()>=500?"upstream_5xx":response.statusCode()>=400?"upstream_4xx":"contract_or_other";
            try(var input=response.body()) {
                long streamRemaining=deadline-System.currentTimeMillis();
                if(streamRemaining<=0)throw new ApiException(504,"request_deadline_exceeded");
                Runnable closeInput=()->{try{input.close();}catch(IOException ignored){}};
                var timer=deadlines.schedule(closeInput,streamRemaining,java.util.concurrent.TimeUnit.MILLISECONDS);
                AutoCloseable cancellation=null;
                try{
                    if(executions!=null)cancellation=executions.onCancel(execution,token,actor,closeInput);
                    check(response.statusCode());
                    var reader=new BufferedReader(new InputStreamReader(input,java.nio.charset.StandardCharsets.UTF_8));
                    String event="message",line;StringBuilder data=new StringBuilder();
                    while((line=reader.readLine())!=null) {
                        if(System.currentTimeMillis()>=deadline){outcome="io_timeout";throw new ApiException(504,"request_deadline_exceeded");}
                        if(line.length()>1_000_000 || data.length()>2_000_000)throw new ApiException(502,"python_event_too_large");
                        if(line.isEmpty()) {if(!data.isEmpty())consumer.accept(event,json.read(data.toString()));event="message";data.setLength(0);}
                        else if(line.startsWith("event:"))event=line.substring(6).trim();
                        else if(line.startsWith("data:")){if(!data.isEmpty())data.append('\n');data.append(line.substring(5).stripLeading());}
                    }
                    if(System.currentTimeMillis()>=deadline){outcome="io_timeout";throw new ApiException(504,"request_deadline_exceeded");}
                    if(executions!=null)executions.check(execution,token,actor);
                    outcome="success";
                }finally{
                    timer.cancel(false);
                    if(cancellation!=null)try{cancellation.close();}catch(Exception ignored){}
                }
            }
        }catch(InterruptedException error){outcome="interrupted";Thread.currentThread().interrupt();throw new ApiException(503,"python_request_interrupted");}
        catch(IOException error){
            if(executions!=null)try{executions.check(execution,token,actor);}catch(ApiException revoked){outcome="interrupted";throw revoked;}
            if(System.currentTimeMillis()>=deadline){outcome="io_timeout";throw new ApiException(504,"request_deadline_exceeded");}
            outcome=RpcTelemetry.io(error);throw error;
        }
        finally{telemetry.end(start,outcome);}
    }
    static String segment(String value){return URLEncoder.encode(value,java.nio.charset.StandardCharsets.UTF_8).replace("+","%20");}
    private void check(int status){if(status>=200 && status<300)return;throw new ApiException(status>=500?503:status,"python_request_rejected");}
    int pendingDeadlineTimers(){return deadlines.getQueue().size();}
    Map<String,Object> transportSnapshot(){return Map.of("isolated",gatewayRequired,"workers",32,"active",streamWorkers.getActiveCount(),"queued",streamWorkers.getQueue().size(),"timers_pending",pendingDeadlineTimers());}
    @jakarta.annotation.PreDestroy void close(){jsonRpc.close();streamWorkers.shutdownNow();deadlines.shutdownNow();http.shutdownNow();}
}
