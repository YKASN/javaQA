package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable acceptance is a local transaction. MQ notifications are replayable hints, never authority. */
@Service
class ChatHistory {
    final MyBatisDatabase db;private final Json json;final ChatHistorySettings settings;
    private final TransactionTemplate transactions;
    private final ChatWindowUpdater windows;
    ChatHistory(MyBatisDatabase db,Json json,ChatHistorySettings settings,PlatformTransactionManager manager){
        this(db,json,settings,manager,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    ChatHistory(MyBatisDatabase db,Json json,ChatHistorySettings settings,PlatformTransactionManager manager,ChatWindowUpdater windows){
        this.db=db;this.json=json;this.settings=settings;this.transactions=new TransactionTemplate(manager);this.windows=windows;
    }
    private Map<String,Object> chat(String chat){
        var rows=db.queryForList("SELECT * FROM app_chats WHERE id=? FOR UPDATE",chat);
        if(rows.isEmpty())throw new ApiException(404,"resource_not_found");return rows.getFirst();
    }
    private static long n(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    void admit(){
        if(settings.mode().equals("sync"))return;
        var stats=stats();
        if(Math.max(stats.get("pending"),stats.get("outbox_pending"))>=settings.maxPending()
                || Math.max(stats.get("oldest_pending_ms"),stats.get("oldest_outbox_ms"))>=settings.maxAgeMs())
            throw new ApiException(429,"history_capacity_full");
    }
    Map<String,Long> stats(){
        Long count=db.queryForObject("SELECT COUNT(*) FROM app_chat_events WHERE projected=FALSE",Long.class);
        Long oldest=db.queryForObject("SELECT COALESCE(MIN(committed_at),0) FROM app_chat_events WHERE projected=FALSE",Long.class);
        Long dead=db.queryForObject("SELECT COUNT(*) FROM app_chat_outbox WHERE status='dead'",Long.class);
        var outbox=db.queryForList("SELECT COUNT(*) AS pending,COALESCE(MIN(e.committed_at),0) AS oldest FROM app_chat_outbox o JOIN app_chat_events e ON e.event_id=o.event_id WHERE o.status IN ('pending','sending','dead')").getFirst();
        long waiting=n(outbox,"pending"),age=waiting==0?0L:Math.max(0,Json.now()-n(outbox,"oldest"));
        return Map.of("pending",count,"oldest_pending_ms",count==0?0L:Math.max(0,Json.now()-oldest),"dead",dead,"outbox_pending",waiting,"oldest_outbox_ms",age);
    }
    void append(String chat,String id,String role,JsonNode parts,int revision){
        transactions.executeWithoutResult(tx->{
            var row=chat(chat);
            if(!List.of("user","assistant").contains(role) || !parts.isArray())throw new ApiException(422,"invalid_message");
            for(JsonNode part:parts)if(part.path("type").asText().equals("data-simulation") || part.path("simulated").asBoolean()
                    || part.path("data").path("simulated").asBoolean())throw new ApiException(422,"simulated_history_forbidden");
            if(n(row,"revision")!=revision)throw new ApiException(409,"chat_changed");
            String mode=settings.mode();String previous=row.get("history_mode").toString();
            if(!previous.equals(mode) && n(row,"event_offset")>0)throw new ApiException(409,"history_migration_required");
            int seq=(int)n(row,"next_seq");
            if(seq==0)seq=db.queryForObject("SELECT COALESCE(MAX(seq),0)+1 FROM app_messages WHERE chat_id=?",Integer.class,chat);
            var payload=json.object().put("id",id).put("chat_id",chat).put("seq",seq).put("revision",revision)
                .put("role",role).put("parts",json.write(parts)).put("created_at",Json.now());
            if(!mode.equals("async"))insert("app_messages",payload);
            db.update("UPDATE app_chats SET next_seq=?,content_version=content_version+1,detail_version=detail_version+1,history_mode=? WHERE id=?",seq+1,mode,chat);
            if(!mode.equals("sync"))event(row,chat,"append",id,payload,mode);
            if(windows!=null){
                long previousVersion=n(row,"content_version");
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                    @Override public void afterCommit(){windows.committed(chat,revision,previousVersion,payload);}
                });
            }
        });
    }
    private void insert(String table,JsonNode message){
        db.update("INSERT INTO "+table+"(id,chat_id,seq,revision,role,parts,created_at) VALUES(?,?,?,?,?,?,?)",
            message.path("id").asText(),message.path("chat_id").asText(),message.path("seq").asInt(),message.path("revision").asInt(),
            message.path("role").asText(),message.path("parts").asText(),message.path("created_at").asLong());
    }
    private void event(Map<String,Object> row,String chat,String type,String message,JsonNode payload,String mode){
        String id=Json.id(),raw=json.write(payload);long offset=n(row,"event_offset")+1;
        db.update("INSERT INTO app_chat_events(event_id,chat_id,event_offset,revision,event_type,projection_mode,message_id,payload,payload_hash,committed_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,chat,offset,n(row,"revision"),type,mode,message,raw,Json.hash(raw),Json.now());
        db.update("INSERT INTO app_chat_outbox(event_id,status,attempts,next_attempt_at,lease_until) VALUES(?,'pending',0,0,0)",id);
        db.update("UPDATE app_chats SET event_offset=? WHERE id=?",offset,chat);
    }
    void truncated(String chat,int firstSequence){
        transactions.executeWithoutResult(tx->{
            var row=chat(chat);String mode=row.get("history_mode").toString();
            // Truncation is already synchronously applied to the authoritative view by the caller.
            if(!mode.equals("sync"))event(row,chat,"truncate",null,json.object().put("first_seq",firstSequence),mode);
        });
    }
    void deleting(String chat){
        transactions.executeWithoutResult(tx->{
            var row=chat(chat);String mode=row.get("history_mode").toString();long offset=n(row,"event_offset")+1;
            if(!mode.equals("sync"))event(row,chat,"delete",null,json.object(),mode);
            db.update("INSERT INTO app_chat_history_tombstones(chat_id,deletion_offset,deleted_at) VALUES(?,?,?)",chat,offset,Json.now());
            db.update("DELETE FROM app_chat_history_projection WHERE chat_id=?",chat);
            // Deleted events are settled locally; no missing chat row can resurrect them later.
            for(var e:db.queryForList("SELECT event_id FROM app_chat_events WHERE chat_id=?",chat))markApplied(e.get("event_id").toString());
        });
    }
    void repair(String chat){
        var rows=db.queryForList("SELECT history_mode,event_offset,projected_offset FROM app_chats WHERE id=?",chat);
        if(rows.isEmpty() || !rows.getFirst().get("history_mode").equals("async"))return;
        if(n(rows.getFirst(),"event_offset")>n(rows.getFirst(),"projected_offset"))
            projectChat(chat,n(rows.getFirst(),"event_offset"),settings.readRepairLimit());
    }
    void repairMessage(String id){
        var events=db.queryForList("SELECT chat_id FROM app_chat_events WHERE message_id=? ORDER BY event_offset DESC LIMIT 1",id);
        if(!events.isEmpty())repair(events.getFirst().get("chat_id").toString());
    }
    void consume(String eventId,String expectedHash){
        var rows=db.queryForList("SELECT * FROM app_chat_events WHERE event_id=?",eventId);
        if(rows.isEmpty())throw new ApiException(409,"unknown_history_event");
        var event=rows.getFirst();
        if(!Json.equal(event.get("payload_hash").toString(),expectedHash))throw new ApiException(409,"history_event_conflict");
        projectChat(event.get("chat_id").toString(),n(event,"event_offset"),1000);
    }
    void projectChat(String chatId,long target,int limit){
        transactions.executeWithoutResult(tx->{
            // The chat row serializes local reader repair and MQ consumer projection.
            var chats=db.queryForList("SELECT * FROM app_chats WHERE id=? FOR UPDATE",chatId);
            if(chats.isEmpty()){
                if(db.queryForList("SELECT chat_id FROM app_chat_history_tombstones WHERE chat_id=?",chatId).isEmpty())throw new ApiException(409,"history_chat_missing");
                for(var e:db.queryForList("SELECT event_id FROM app_chat_events WHERE chat_id=? AND event_offset<=? LIMIT ?",chatId,target,limit))markApplied(e.get("event_id").toString());
                return;
            }
            var state=chats.getFirst();long checkpoint=n(state,"projected_offset");if(target<=checkpoint)return;
            if(target-checkpoint>limit)throw new ApiException(503,"history_projection_pending");
            var events=db.queryForList("SELECT * FROM app_chat_events WHERE chat_id=? AND event_offset>? AND event_offset<=? ORDER BY event_offset LIMIT ?",chatId,checkpoint,target,limit);
            for(var e:events){
                if(n(e,"event_offset")!=checkpoint+1)throw new ApiException(409,"history_event_gap");
                String raw=e.get("payload").toString();if(!Json.hash(raw).equals(e.get("payload_hash")))throw new ApiException(409,"history_event_corrupt");
                JsonNode payload=json.read(raw);String mode=e.get("projection_mode").toString();
                String table=mode.equals("shadow")?"app_chat_history_projection":"app_messages";
                switch(e.get("event_type").toString()){
                    case "append" -> {
                        var existing=db.queryForList("SELECT parts,chat_id,seq FROM "+table+" WHERE id=?",payload.path("id").asText());
                        if(existing.isEmpty())insert(table,payload);
                        else if(!existing.getFirst().get("parts").equals(payload.path("parts").asText()) || !existing.getFirst().get("chat_id").equals(chatId)
                                || n(existing.getFirst(),"seq")!=payload.path("seq").asLong())throw new ApiException(409,"history_message_conflict");
                    }
                    case "truncate" -> db.update("DELETE FROM "+table+" WHERE chat_id=? AND seq>=?",chatId,payload.path("first_seq").asInt());
                    case "delete" -> db.update("DELETE FROM "+table+" WHERE chat_id=?",chatId);
                    default -> throw new ApiException(409,"unknown_history_event_type");
                }
                markApplied(e.get("event_id").toString());checkpoint++;
            }
            if(checkpoint!=target)throw new ApiException(409,"history_event_gap");
            db.update("UPDATE app_chats SET projected_offset=? WHERE id=?",checkpoint,chatId);
        });
    }
    private void markApplied(String event){
        if(db.queryForList("SELECT event_id FROM app_chat_history_inbox WHERE event_id=?",event).isEmpty())
            db.update("INSERT INTO app_chat_history_inbox(event_id,applied_at) VALUES(?,?)",event,Json.now());
        db.update("UPDATE app_chat_events SET projected=TRUE WHERE event_id=?",event);
    }
}
