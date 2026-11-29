package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class AsyncDelivery {
    final AsyncJobs jobs;final ObjectProvider<AsyncTransport> transport;final AsyncComputeClient compute;
    final DocumentBuilds documents;final AsyncIdempotency redis;final Json json;
    record Running(AsyncJobs.Claim claim,AsyncTransport.Delivery delivery){}
    private final Map<String,Running> running=new ConcurrentHashMap<>();
    final LongAdder sendFailures=new LongAdder(),receiveFailures=new LongAdder(),ackFailures=new LongAdder();
    AsyncDelivery(AsyncJobs jobs,ObjectProvider<AsyncTransport> transport,AsyncComputeClient compute,DocumentBuilds documents,AsyncIdempotency redis,Json json){
        this.jobs=jobs;this.transport=transport;this.compute=compute;this.documents=documents;this.redis=redis;this.json=json;
    }
    @Scheduled(scheduler="documentDelivery",fixedDelayString="${javaqa.async.publish-ms:1000}")
    void publish(){
        var wire=transport.getIfAvailable();if(wire==null)return;
        for(var row:jobs.db.queryForList("SELECT o.event_id,o.job_id,o.attempts,j.kind,j.input_hash FROM app_async_outbox o JOIN app_async_jobs j ON o.job_id=j.job_id WHERE j.kind='KB' AND o.status IN ('PENDING','SENDING') AND o.lease_until<=? AND o.next_attempt_at<=? AND j.status IN "+AsyncJobs.LIVE+" ORDER BY j.created_at LIMIT 20",Json.now(),Json.now())){
            String id=AsyncJobs.s(row,"job_id"),token=Json.id();
            if(jobs.db.update("UPDATE app_async_outbox SET status='SENDING',worker_token=?,lease_until=?,attempts=attempts+1 WHERE job_id=? AND status IN ('PENDING','SENDING') AND lease_until<=?",token,Json.now()+10000,id,Json.now())==0)continue;
            boolean success=false;try{wire.send(AsyncJobs.s(row,"kind"),id,AsyncJobs.s(row,"input_hash"));success=true;}catch(Exception failure){sendFailures.increment();}
            finishSend(id,token,success,AsyncJobs.n(row,"attempts")+1);
        }
    }
    int finishSend(String id,String token,boolean success,long attempts){
        return jobs.db.update("UPDATE app_async_outbox SET status=?,lease_until=0,next_attempt_at=?,sent_at=? WHERE job_id=? AND worker_token=? AND status='SENDING' AND lease_until>?",
            success?"SENT":attempts>=12?"DEAD":"PENDING",success?0:Json.now()+Math.min(30000,500L<<Math.min(attempts,6)),success?Json.now():0,id,token,Json.now());
    }
    @Scheduled(scheduler="documentConsumers",fixedDelayString="${javaqa.async.consume-ms:500}") void kb(){receive("KB");}
    void receive(String kind){if(!"KB".equals(kind))throw new IllegalArgumentException("document_jobs_only");var wire=transport.getIfAvailable();if(wire==null)return;
        try{var message=wire.receive(kind);if(message!=null)consume(kind,message);}catch(Exception e){receiveFailures.increment();}}
    void consume(String kind,AsyncTransport.Delivery message)throws Exception{
        AsyncJobs.Claim c;
        try{
            var durable=jobs.get(message.job());
            if(!"KB".equals(kind)||!kind.equals(AsyncJobs.s(durable,"kind"))){message.ack();return;}
            if(redis.completed(message.job(),message.hash()) && AsyncJobs.s(durable,"status").equals("SUCCEEDED") && AsyncJobs.s(durable,"input_hash").equals(message.hash())){message.ack();return;}
            c=jobs.claim(message.job(),message.hash());
        }catch(ApiException e){if(e.status==404||e.status==409){message.ack();return;}throw e;}
        if(c==null){message.ack();return;}
        redis.running(c);running.put(c.id(),new Running(c,message));boolean succeeded=false;
        try{
            var result=compute.call(c,"/documents",json.write(c.input()).getBytes(java.nio.charset.StandardCharsets.UTF_8),null,"application/json");
            var manifest=documents.stage(c,result);
            succeeded=jobs.complete(c,()->documents.publish(c,result),manifest);
        }catch(Exception error){
            String code=error instanceof ApiException?error.getMessage():"async_compute_failed";
            boolean permanent=error instanceof ApiException api&&Set.of(400,403,404,409,410,413,422).contains(api.status);
            jobs.fail(c,code,permanent,()->{});
        }finally{running.remove(c.id());redis.finish(c,succeeded);}
        // Any retry is already durable. ACK loss is harmless; terminal state is checked again.
        try{message.ack();}catch(Exception e){ackFailures.increment();throw e;}
    }
    @Scheduled(scheduler="documentHeartbeats",fixedDelayString="${javaqa.async.heartbeat-ms:10000}")
    void heartbeat(){for(var item:running.values())try{if(jobs.heartbeat(item.claim()))item.delivery().renew();}catch(Exception e){receiveFailures.increment();}}
    @Scheduled(scheduler="documentDelivery",fixedDelayString="${javaqa.async.reconcile-ms:15000}")
    void reconcile(){jobs.reconcile();}
}
