package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL is the durable authority. Redis/MQ duplicates never confer publication rights. */
@Service
class AsyncJobs {
    static final String LIVE="('QUEUED','RETRY_WAIT','RUNNING')";
    final MyBatisDatabase db;final Json json;final AsyncSettings settings;final AsyncMapper mapper;
    final TransactionTemplate tx;
    record Claim(String id,String kind,String resource,long seq,long fence,String token,long deadline,JsonNode input){
        String build(){return "bld_"+id.replace("-","")+"_"+fence;}
    }
    AsyncJobs(MyBatisDatabase db,Json json,AsyncSettings settings,AsyncMapper mapper,PlatformTransactionManager manager){
        this.db=db;this.json=json;this.settings=settings;this.mapper=mapper;tx=new TransactionTemplate(manager);
    }
    Map<String,Object> lock(String resource,String kind){
        mapper.resource(resource,kind);return db.queryForList("SELECT * FROM app_async_resources WHERE resource_key=? FOR UPDATE",resource).getFirst();
    }
    Map<String,Object> get(String id){var rows=db.queryForList("SELECT * FROM app_async_jobs WHERE job_id=?",id);if(rows.isEmpty())throw new ApiException(404,"job_not_found");return rows.getFirst();}
    static long n(Map<String,Object> r,String k){return ((Number)r.get(k)).longValue();}
    static String s(Map<String,Object> r,String k){return Objects.toString(r.get(k),"");}
    Map<String,Object> view(String id){var r=get(id);return Map.of("job_id",id,"kind",s(r,"kind"),"status",s(r,"status"),"attempts",n(r,"attempts"),"error_code",s(r,"error_code"),"created_at",n(r,"created_at"),"updated_at",n(r,"updated_at"),"result",json.read(s(r,"result_summary")));}
    String submit(String kind,String resource,String owner,JsonNode input,long bytes,String dedup,long expected){
        if(!"KB".equals(kind))throw new ApiException(422,"document_jobs_only");
        return tx.execute(t->{
            var r=lock(resource,kind);String payload=json.write(input),hash=Json.hash(payload);
            var duplicates=db.queryForList("SELECT job_id,input_hash FROM app_async_jobs WHERE dedup_key=?",dedup);
            if(!duplicates.isEmpty()){
                if(!hash.equals(s(duplicates.getFirst(),"input_hash")))throw new ApiException(409,"job_idempotency_conflict");
                return s(duplicates.getFirst(),"job_id");
            }
            if(expected>=0 && n(r,"desired_seq")!=expected)throw new ApiException(409,"resource_sequence_changed");
            cancelLocked(resource,"SUPERSEDED");
            var budget=db.queryForList("SELECT * FROM app_async_budget WHERE kind=? FOR UPDATE",kind).getFirst();
            if(n(budget,"pending_count")>=settings.maxPending||bytes<0||bytes>settings.maxBytes-n(budget,"pending_bytes"))throw new ApiException(429,"async_backlog_full");
            if(!owner.isEmpty() && db.queryForObject("SELECT COUNT(*) FROM app_async_jobs WHERE kind=? AND owner_id=? AND status IN "+LIVE,Long.class,kind,owner)>=settings.perOwner)
                throw new ApiException(429,"async_owner_backlog_full");
            long seq=n(r,"desired_seq")+1,now=Json.now();String id=Json.id();
            db.update("UPDATE app_async_resources SET desired_seq=?,tombstone=FALSE WHERE resource_key=?",seq,resource);
            db.update("INSERT INTO app_async_jobs(job_id,kind,resource_key,resource_seq,dedup_key,input_payload,input_hash,size_bytes,owner_id,status,attempts,fence,lease_until,next_attempt_at,deadline_at,created_at,updated_at,error_code,result_summary) VALUES(?,?,?,?,?,?,?,?,?,'QUEUED',0,0,0,0,?,?,?,'','{}')",
                id,kind,resource,seq,dedup,payload,hash,bytes,owner,now+settings.deadlineMs,now,now);
            db.update("INSERT INTO app_async_outbox(event_id,job_id,status,attempts,next_attempt_at,lease_until) VALUES(?,?,'PENDING',0,0,0)",id,id);
            db.update("UPDATE app_async_budget SET pending_count=pending_count+1,pending_bytes=pending_bytes+? WHERE kind=?",bytes,kind);
            return id;
        });
    }
    void cancel(String resource,String kind){tx.executeWithoutResult(t->{lock(resource,kind);cancelLocked(resource,"CANCELLED");db.update("UPDATE app_async_resources SET desired_seq=desired_seq+1,tombstone=TRUE WHERE resource_key=?",resource);});}
    private void cancelLocked(String resource,String state){
        for(var row:db.queryForList("SELECT * FROM app_async_jobs WHERE resource_key=? AND status IN "+LIVE+" FOR UPDATE",resource))terminal(row,state,"resource_changed",json.object());
    }
    private void terminal(Map<String,Object> row,String state,String error,JsonNode result){
        if(db.update("UPDATE app_async_jobs SET status=?,lease_until=0,updated_at=?,error_code=?,result_summary=? WHERE job_id=? AND status IN "+LIVE,state,Json.now(),error,json.write(result),s(row,"job_id"))==1){
            db.update("UPDATE app_async_budget SET pending_count=pending_count-1,pending_bytes=pending_bytes-? WHERE kind=?",n(row,"size_bytes"),s(row,"kind"));
            db.update("UPDATE app_async_outbox SET status='DONE',lease_until=0 WHERE job_id=?",s(row,"job_id"));
            db.update("UPDATE app_async_attempts SET status=?,finished_at=?,error_code=? WHERE job_id=? AND status='RUNNING'",state,Json.now(),error,s(row,"job_id"));
        }
    }
    Claim claim(String id,String hash){return tx.execute(t->{
        var initial=get(id);if(!"KB".equals(s(initial,"kind")))throw new ApiException(409,"document_jobs_only");var resource=lock(s(initial,"resource_key"),s(initial,"kind"));
        var row=db.queryForList("SELECT * FROM app_async_jobs WHERE job_id=? FOR UPDATE",id).getFirst();
        if(!s(row,"input_hash").equals(hash))throw new ApiException(409,"job_message_mismatch");
        if(!Set.of("QUEUED","RETRY_WAIT","RUNNING").contains(s(row,"status")))return null;
        long now=Json.now();
        if(n(resource,"desired_seq")!=n(row,"resource_seq")){terminal(row,"SUPERSEDED","resource_changed",json.object());return null;}
        if(n(row,"deadline_at")<=now){terminal(row,"EXPIRED","job_deadline_exceeded",json.object());return null;}
        if(n(row,"lease_until")>now || n(row,"next_attempt_at")>now)return null;
        if(n(row,"attempts")>=settings.maxAttempts){terminal(row,"FAILED","attempts_exhausted",json.object());return null;}
        db.update("UPDATE app_async_attempts SET status='LEASE_EXPIRED',finished_at=?,error_code='lease_expired' WHERE job_id=? AND status='RUNNING'",now,id);
        long fence=n(row,"fence")+1;String token=Json.id();
        db.update("UPDATE app_async_jobs SET status='RUNNING',attempts=attempts+1,fence=?,worker_token=?,lease_until=?,updated_at=? WHERE job_id=?",fence,token,Math.min(now+settings.leaseMs,n(row,"deadline_at")),now,id);
        db.update("INSERT INTO app_async_attempts(job_id,fence,worker_token,status,started_at) VALUES(?,?,?,'RUNNING',?)",id,fence,token,now);
        return new Claim(id,s(row,"kind"),s(row,"resource_key"),n(row,"resource_seq"),fence,token,n(row,"deadline_at"),json.read(s(row,"input_payload")));
    });}
    boolean valid(Claim c){
        return db.queryForObject("SELECT COUNT(*) FROM app_async_jobs j JOIN app_async_resources r ON j.resource_key=r.resource_key WHERE j.job_id=? AND j.status='RUNNING' AND j.fence=? AND j.worker_token=? AND j.lease_until>? AND j.deadline_at>? AND r.desired_seq=j.resource_seq AND r.tombstone=FALSE",Long.class,c.id,c.fence,c.token,Json.now(),Json.now())==1;
    }
    boolean heartbeat(Claim c){return db.update("UPDATE app_async_jobs SET lease_until=? WHERE job_id=? AND status='RUNNING' AND worker_token=? AND fence=? AND lease_until>? AND deadline_at>?",Math.min(Json.now()+settings.leaseMs,c.deadline),c.id,c.token,c.fence,Json.now(),Json.now())==1;}
    boolean complete(Claim c,Runnable publish,JsonNode result){return tx.execute(t->{
        lock(c.resource,c.kind);var row=db.queryForList("SELECT * FROM app_async_jobs WHERE job_id=? FOR UPDATE",c.id).getFirst();
        if(!valid(c))return false;
        publish.run();if(!valid(c))throw new ApiException(409,"stale_worker");terminal(row,"SUCCEEDED","",result);return true;
    });}
    void fail(Claim c,String error,boolean permanent,Runnable finalFailure){tx.executeWithoutResult(t->{
        lock(c.resource,c.kind);var row=db.queryForList("SELECT * FROM app_async_jobs WHERE job_id=? FOR UPDATE",c.id).getFirst();
        if(!valid(c))return;
        if(permanent || n(row,"attempts")>=settings.maxAttempts){finalFailure.run();terminal(row,"FAILED",error,json.object());}
        else{
            long next=Json.now()+Math.min(30000,1000L<<Math.min(n(row,"attempts"),5));
            db.update("UPDATE app_async_jobs SET status='RETRY_WAIT',lease_until=0,next_attempt_at=?,updated_at=?,error_code=? WHERE job_id=?",next,Json.now(),error,c.id);
            db.update("UPDATE app_async_attempts SET status='FAILED',finished_at=?,error_code=? WHERE job_id=? AND fence=?",Json.now(),error,c.id,c.fence);
            db.update("UPDATE app_async_outbox SET status='PENDING',attempts=0,next_attempt_at=?,lease_until=0 WHERE job_id=?",next,c.id);
        }
    });}
    void reconcile(){
        for(var row:db.queryForList("SELECT job_id,kind,resource_key FROM app_async_jobs WHERE kind='KB' AND status IN "+LIVE+" AND lease_until<=? AND next_attempt_at<=? ORDER BY created_at LIMIT 50",Json.now(),Json.now())){
            tx.executeWithoutResult(t->{lock(s(row,"resource_key"),s(row,"kind"));var current=get(s(row,"job_id"));
                if(!Set.of("QUEUED","RETRY_WAIT","RUNNING").contains(s(current,"status"))||n(current,"lease_until")>Json.now())return;
                if(n(current,"deadline_at")<=Json.now())terminal(current,"EXPIRED","job_deadline_exceeded",json.object());
                else db.update("UPDATE app_async_outbox SET status='PENDING',attempts=0,next_attempt_at=0,lease_until=0 WHERE job_id=? AND lease_until<=? AND (status='DEAD' OR (status='SENT' AND sent_at<?))",s(current,"job_id"),Json.now(),Json.now()-settings.leaseMs);
            });
        }
    }
}
