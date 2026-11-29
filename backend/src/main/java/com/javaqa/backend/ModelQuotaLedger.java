package com.javaqa.backend;

import io.lettuce.core.*;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;

/** Durable, fail-closed quota authority. No source authorization decisions are stored here. */
@Service
class ModelQuotaLedger {
    record Reservation(String id,String fingerprint,List<String> keys,long reserved,int attemptLimit) {}
    private final ModelGuardSettings s;
    private final RedisClient client;
    private StatefulRedisConnection<String,String> connection;
    private String runId="";
    private volatile String ledgerEpoch="";
    private long healthyAt,recoverUntil;
    private volatile boolean poisoned;
    private volatile boolean closing;
    private volatile String healthStatus="unchecked";
    private volatile String lastErrorType="";
    private final LongAdder redisFailures=new LongAdder();
    private final ScheduledThreadPoolExecutor healthMonitor=new ScheduledThreadPoolExecutor(1,Thread.ofPlatform().daemon(true).name("model-quota-health").factory());
    private final String quotaScript,rateScript;
    private final LongAdder reserved=new LongAdder(),settled=new LongAdder(),unknown=new LongAdder(),rejected=new LongAdder();
    ModelQuotaLedger(ModelGuardSettings settings){
        s=settings;
        var uri=RedisURI.Builder.redis(s.host,s.port).withTimeout(Duration.ofMillis(300));
        if(!s.password.isBlank())uri.withPassword(s.password.toCharArray());
        client=RedisClient.create(uri.build());
        client.setOptions(ClientOptions.builder().autoReconnect(false).requestQueueSize(32)
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(200)).build())
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build());
        quotaScript=resource("quota.lua");rateScript=resource("rate.lua");
        healthMonitor.setRemoveOnCancelPolicy(true);
        if(s.enabled)healthMonitor.scheduleWithFixedDelay(this::monitor,0,1,TimeUnit.SECONDS);else healthStatus="disabled";
    }
    private static String resource(String name){
        try(var input=ModelQuotaLedger.class.getResourceAsStream("/model-guard/"+name)){
            if(input==null)throw new IllegalStateException("missing_quota_script");
            return new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }catch(IOException e){throw new IllegalStateException(e);}
    }
    private synchronized void healthy(){
        if(closing)throw new ModelGuardException(503,"quota_unavailable",1000);
        if(poisoned)throw new ModelGuardException(503,"quota_ledger_uncertain",60000);
        long now=System.nanoTime();
        if(connection==null || !connection.isOpen()){
            if(connection!=null)connection.close();connection=client.connect();healthyAt=0;
        }
        if(now-healthyAt>1_000_000_000L || healthyAt==0){
            var c=connection.sync();String server=c.info("server"),persistence=c.info("persistence");
            String id=field(server,"run_id");
            if(id.isEmpty() || !"1".equals(field(persistence,"aof_enabled"))
                || !"ok".equals(field(persistence,"aof_last_write_status"))
                || !"ok".equals(field(persistence,"aof_last_bgrewrite_status"))
                || !"ok".equals(field(persistence,"rdb_last_bgsave_status"))
                || !"0".equals(field(persistence,"loading"))
                || !"noeviction".equals(c.configGet("maxmemory-policy").get("maxmemory-policy"))
                || !Set.of("everysec","always").contains(c.configGet("appendfsync").get("appendfsync")))
                throw new ModelGuardException(503,"quota_persistence_unhealthy",1000);
            String epoch=c.get(s.namespace+"meta:epoch");
            if(id.equals(runId) && !ledgerEpoch.isEmpty() && !ledgerEpoch.equals(epoch)){
                poisoned=true;throw new ModelGuardException(503,"quota_epoch_changed",60000);
            }
            if(epoch==null){c.setnx(s.namespace+"meta:epoch",Json.id());epoch=c.get(s.namespace+"meta:epoch");}
            ledgerEpoch=epoch;
            if(!id.equals(runId)){runId=id;recoverUntil=System.nanoTime()+s.recoveryMs*1_000_000L;}
            healthyAt=now;
        }
        if(System.nanoTime()<recoverUntil){healthStatus="quota_recovering";throw new ModelGuardException(503,"quota_recovering",(recoverUntil-System.nanoTime())/1_000_000);}
        healthStatus="ready";
    }
    private void monitor(){
        if(closing)return;
        try{healthy();}catch(ApiException error){healthStatus=error.getMessage();}
        catch(RuntimeException error){redisFailure(error);healthStatus="quota_unavailable";synchronized(this){healthyAt=0;if(connection!=null){connection.close();connection=null;}recoverUntil=System.nanoTime()+s.recoveryMs*1_000_000L;}}
    }
    private void redisFailure(RuntimeException error){redisFailures.increment();lastErrorType=error.getClass().getSimpleName();}
    private static String field(String info,String key){for(String row:info.split("\r?\n"))if(row.startsWith(key+":"))return row.substring(key.length()+1).trim();return "";}
    private List<Long> eval(String script,List<String> keys,List<String> args,boolean health){
        try{
            if(health)healthy();
            var actualArgs=new ArrayList<>(args);actualArgs.set(actualArgs.size()-1,ledgerEpoch);
            List<Long> result=null;
            for(int i=0;i<16;i++){
                result=connection.sync().eval(script,ScriptOutputType.MULTI,keys.toArray(String[]::new),actualArgs.toArray(String[]::new));
                if(result==null || result.size()!=2 || result.getFirst()!=-2)break;
            }
            if(result==null || result.size()!=2 || result.getFirst()==-3){poisoned=true;throw new ModelGuardException(503,"quota_ledger_uncertain",60000);}
            if(result.getFirst()==-7){poisoned=true;throw new ModelGuardException(503,"quota_epoch_changed",60000);}
            return result;
        }catch(ApiException error){throw error;}
        catch(RuntimeException error){
            redisFailure(error);
            // A command may have executed although its reply was lost. Do not blindly retry or send.
            synchronized(this){
                if(error instanceof RedisCommandExecutionException)poisoned=true;
                healthyAt=0;recoverUntil=System.nanoTime()+s.recoveryMs*1_000_000L;
                if(connection!=null){connection.close();connection=null;}
            }
            var unavailable=new ModelGuardException(503,"quota_unavailable",1000);
            unavailable.initCause(error);throw unavailable;
        }
    }
    void ingress(String actor,String route){
        if(!s.enabled)return;
        String user=Json.hash(actor),endpoint=Json.hash(route);
        var keys=List.of(s.namespace+"rate:global:second",s.namespace+"rate:global:minute",
            s.namespace+"rate:user:"+user+":second",s.namespace+"rate:user:"+user+":minute",s.namespace+"rate:route:"+endpoint,s.namespace+"meta:epoch");
        var r=eval(rateScript,keys,List.of(Json.id(),"1000",""+s.globalSecond,"60000",""+s.globalMinute,
            "1000",""+s.userSecond,"60000",""+s.userMinute,"60000",""+s.globalMinute,ledgerEpoch),true);
        if(r.getFirst()!=1){rejected.increment();throw new ModelGuardException(r.getFirst()==0?429:503,r.getFirst()==0?"request_rate_limited":"quota_maintenance_busy",r.get(1));}
    }
    Reservation reserve(String actor,String execution,String model,String attempt,String payload,long tokens){
        return reserve(actor,execution,model,attempt,payload,tokens,s.maxAttempts);
    }
    Reservation reserve(String actor,String execution,String model,String attempt,String payload,long tokens,int attemptLimit){
        var keys=new ArrayList<String>();
        keys.add(s.namespace+"attempt:"+attempt);keys.add(s.namespace+"execution:"+Json.hash(execution));
        String group=Json.hash(s.account);
        for(String dimension:List.of("account:"+group,"model:"+group+":"+Json.hash(model),"actor:"+group+":"+Json.hash(actor)))
            for(String suffix:List.of(":rpm",":expiry",":weights",":total"))keys.add(s.namespace+dimension+suffix);
        keys.add(s.namespace+"meta:epoch");
        String fp=Json.hash(actor+"\n"+execution+"\n"+model+"\n"+payload);
        var reservation=new Reservation(attempt,fp,List.copyOf(keys),tokens,attemptLimit);
        var r=eval(quotaScript,keys,args("reserve",reservation,tokens),true);
        if(r.getFirst()!=1){
            rejected.increment();
            String code=switch(r.getFirst().intValue()){
                case 0->"model_rpm_exhausted";case -1->"model_tokens_exhausted";case -2->"quota_maintenance_busy";
                case 2->"model_attempt_already_recorded";case -4->"model_attempt_conflict";case -5->"model_attempt_limit";
                default->"quota_ledger_uncertain";};
            int status=Set.of(0L,-1L,-5L).contains(r.getFirst())?429:Set.of(2L,-4L).contains(r.getFirst())?409:503;
            throw new ModelGuardException(status,code,r.get(1));
        }
        reserved.increment();return reservation;
    }
    private List<String> args(String op,Reservation r,long amount){return List.of(op,r.id(),r.fingerprint(),""+amount,""+r.attemptLimit(),
        ""+s.rpm,""+s.tpm,""+s.modelRpm,""+s.modelTpm,""+s.userRpm,""+s.userTpm,ledgerEpoch);}
    void dispatch(Reservation r){transition("dispatch",r,r.reserved());}
    void settle(Reservation r,long usage){
        if(transition("settle",r,usage))settled.increment();
        if(usage>r.reserved()){poisoned=true;throw new ModelGuardException(503,"token_accounting_underestimated",60000);}
    }
    void unknown(Reservation r){if(transition("unknown",r,r.reserved()))unknown.increment();}
    void cancel(Reservation r){transition("cancel",r,0);}
    Map<String,Object> reconcile(String attempt,long usage,String expectedFingerprint){
        if(!s.enabled || !attempt.matches("[A-Za-z0-9_-]{1,100}") || usage<0 || usage>100000000)throw new ApiException(422,"invalid_quota_reconciliation");
        healthy();
        try{
            String raw=connection.sync().get(s.namespace+"attempt:"+attempt);
            if(raw==null)throw new ApiException(404,"model_attempt_not_found");
            var rec=new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
            String fp=rec.path("fp").asText();
            if(!Json.equal(fp,expectedFingerprint))throw new ApiException(409,"model_attempt_conflict");
            if(!Set.of("DISPATCHED","UNKNOWN","SETTLED").contains(rec.path("state").asText()))throw new ApiException(409,"model_attempt_not_dispatched");
            var keys=new ArrayList<String>();rec.path("keys").forEach(k->keys.add(k.asText()));
            if(keys.size()!=15 || !keys.getFirst().equals(s.namespace+"attempt:"+attempt) || keys.stream().anyMatch(k->!k.startsWith(s.namespace)))
                throw new ApiException(503,"quota_ledger_uncertain");
            if(rec.path("state").asText().equals("SETTLED") && rec.path("actual").asLong()!=usage)throw new ApiException(409,"quota_already_settled_differently");
            if(transition("reconcile",new Reservation(attempt,fp,List.copyOf(keys),rec.path("amount").asLong(),s.maxAttempts),usage))settled.increment();
            if(usage>rec.path("amount").asLong()){poisoned=true;throw new ModelGuardException(503,"token_accounting_underestimated",60000);}
            return Map.of("attempt_id",attempt,"settled",true,"actual_tokens",usage);
        }catch(ApiException error){throw error;}catch(Exception error){throw new ApiException(503,"quota_reconciliation_failed");}
    }
    private boolean transition(String op,Reservation r,long amount){
        var result=eval(quotaScript,r.keys(),args(op,r,amount),true);
        if(result.getFirst()!=1 && result.getFirst()!=2)throw new ModelGuardException(503,"quota_transition_rejected",1000);
        return result.getFirst()==1;
    }
    Map<String,Object> snapshot(){return Map.of("enabled",s.enabled,"reserved",reserved.sum(),"settled",settled.sum(),"unknown",unknown.sum(),
        "rejected",rejected.sum(),"ledger_uncertain",poisoned,"recovering",System.nanoTime()<recoverUntil,"health",healthStatus,
        "redis_failures",redisFailures.sum(),"last_error_type",lastErrorType);}
    @PreDestroy void close(){closing=true;healthMonitor.shutdownNow();synchronized(this){if(connection!=null)connection.close();client.shutdown();}}
}
