package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ChatHistoryDelivery {
    private final ChatHistory history;private final MyBatisDatabase db;private final ObjectProvider<ChatHistoryTransport> transport;
    private final TransactionTemplate transactions;
    final LongAdder sendFailures=new LongAdder(),receiveFailures=new LongAdder();
    @org.springframework.beans.factory.annotation.Autowired RedisChatTurns redisTurns;
    ChatHistoryDelivery(ChatHistory history,MyBatisDatabase db,ObjectProvider<ChatHistoryTransport> transport,PlatformTransactionManager manager){
        this.history=history;this.db=db;this.transport=transport;this.transactions=new TransactionTemplate(manager);
    }
    @Scheduled(scheduler="chatMaintenanceScheduler",fixedDelayString="${javaqa.chat-history.publish-ms:1000}")
    void publish(){
        var wire=transport.getIfAvailable();if(wire==null)return;
        if(redisTurns!=null && redisTurns.enabled){
            try{redisTurns.publish(wire);}catch(Exception failed){sendFailures.increment();}
        }
        // A chat's oldest unsent event must be acknowledged before sending its successor.
        var events=db.queryForList("SELECT e.event_id,e.chat_id,e.payload_hash,o.attempts FROM app_chat_events e JOIN app_chat_outbox o ON o.event_id=e.event_id WHERE o.status IN ('pending','sending') AND o.next_attempt_at<=? AND o.lease_until<=? AND NOT EXISTS(SELECT 1 FROM app_chat_events p JOIN app_chat_outbox q ON q.event_id=p.event_id WHERE p.chat_id=e.chat_id AND p.event_offset<e.event_offset AND q.status<>'sent') ORDER BY e.committed_at LIMIT 100",Json.now(),Json.now());
        long deadline=System.nanoTime()+5_000_000_000L;
        for(var event:events){
            if(System.nanoTime()>deadline)break;
            String id=event.get("event_id").toString(),token=Json.id();
            int claimed=db.update("UPDATE app_chat_outbox SET status='sending',worker_token=?,lease_until=?,attempts=attempts+1 WHERE event_id=? AND status IN ('pending','sending') AND lease_until<=?",token,Json.now()+10000,id,Json.now());
            if(claimed==0)continue;
            try{
                wire.send(event.get("chat_id").toString(),id,event.get("payload_hash").toString());
                finish(id,token,true,((Number)event.get("attempts")).intValue()+1);
            }catch(Exception failed){sendFailures.increment();finish(id,token,false,((Number)event.get("attempts")).intValue()+1);}
        }
    }
    int finish(String id,String token,boolean success,int attempts){
        long delay=Math.min(30000,500L*(1L<<Math.min(attempts,6)))+ThreadLocalRandom.current().nextInt(250);
        return db.update("UPDATE app_chat_outbox SET status=?,next_attempt_at=?,lease_until=0,last_error_code=? WHERE event_id=? AND status='sending' AND worker_token=? AND lease_until>?",
            success?"sent":attempts>=5?"dead":"pending",success?0L:Json.now()+delay,success?null:"history_send_failed",id,token,Json.now());
    }
    @Scheduled(scheduler="chatMaintenanceScheduler",fixedDelayString="${javaqa.chat-history.consume-ms:1000}")
    void receive(){
        var wire=transport.getIfAvailable();if(wire==null)return;
        try{
            if(redisTurns!=null && redisTurns.enabled)wire.poll(history::consume,redisTurns::consume);
            else wire.poll(history::consume);
        }catch(Exception failed){receiveFailures.increment();}
    }
    @Scheduled(scheduler="chatMaintenanceScheduler",fixedDelayString="${javaqa.chat-history.reconcile-ms:30000}")
    void reconcile(){
        if(history.settings.mode().equals("sync"))return;
        // Bounded durable-journal repair also handles broker retention expiry and dead sends.
        for(var row:db.queryForList("SELECT id AS chat_id,event_offset,projected_offset FROM app_chats WHERE event_offset>projected_offset ORDER BY updated_at LIMIT 20")){
            long checkpoint=((Number)row.get("projected_offset")).longValue(),end=Math.min(((Number)row.get("event_offset")).longValue(),checkpoint+100);
            try{history.projectChat(row.get("chat_id").toString(),end,100);}catch(RuntimeException failed){receiveFailures.increment();}
        }
    }
    void retryDead(String event){
        transactions.executeWithoutResult(tx->db.update("UPDATE app_chat_outbox SET status='pending',attempts=0,next_attempt_at=0,lease_until=0,worker_token=NULL WHERE event_id=? AND status='dead'",event));
    }
}
