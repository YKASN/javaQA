package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ChatOperations {
    final Store store;final Json json;final ChatService chats;final ExecutionRegistry executions;
    @org.springframework.beans.factory.annotation.Autowired RedisChatTurns redisTurns;
    ChatOperations(Store store,Json json,ChatService chats,ExecutionRegistry executions){this.store=store;this.json=json;this.chats=chats;this.executions=executions;}
    private void cancelAfterCommit(String actor,String chat){
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                @Override public void afterCommit(){executions.cancelChat(actor,chat);}
            });
        else executions.cancelChat(actor,chat);
    }
    @Transactional void mutate(String actor,String id,String field,String value){
        if(!List.of("title","visibility","weight_mode").contains(field))throw new IllegalArgumentException();
        var row=store.one("SELECT * FROM app_chats WHERE id=? AND owner_id=? FOR UPDATE",id,actor);store.user(actor);
        if(store.flag(row,"busy") || redisTurns!=null && redisTurns.enabled && redisTurns.busy(id,store.number(row,"revision")))throw new ApiException(409,"chat_busy");
        store.db.update("UPDATE app_chats SET "+field+"=?,updated_at=?,detail_version=detail_version+1 WHERE id=?",value,Json.now(),id);
    }
    @Transactional void cancel(String actor,String id){
        store.owned(actor,id);
        // Non-exclusive performance executions also bind to this revision, without setting busy.
        store.db.update("UPDATE app_chats SET busy=FALSE,revision=revision+1 WHERE id=?",id);
        cancelAfterCommit(actor,id);
    }
    @Transactional void delete(String actor,String id){
        var row=store.one("SELECT * FROM app_chats WHERE id=? AND owner_id=? FOR UPDATE",id,actor);store.user(actor);
        store.db.update("UPDATE app_chats SET busy=FALSE,revision=revision+1 WHERE id=?",id);
        if(store.history!=null)store.history.deleting(id);
        store.db.update("UPDATE app_attachments SET scope='draft',chat_id=NULL WHERE chat_id=? AND owner_id=?",id,actor);
        store.db.update("DELETE FROM app_chats WHERE id=?",id);
        cancelAfterCommit(actor,id);
        if(redisTurns!=null && redisTurns.enabled){
            int revision=store.number(row,"revision");
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                @Override public void afterCommit(){
                    try{redisTurns.delete(id,revision);}catch(org.springframework.dao.DataAccessException unavailable){/* Late delivery observes the deleted chat. */}
                }
            });
        }
    }
    @Transactional void truncate(String actor,String message,String chat){
        var row=store.one("SELECT * FROM app_chats WHERE id=? AND owner_id=? FOR UPDATE",chat,actor);store.user(actor);
        if(store.flag(row,"busy") || redisTurns!=null && redisTurns.enabled && redisTurns.busy(chat,store.number(row,"revision")))throw new ApiException(409,"chat_busy");
        if(redisTurns!=null && redisTurns.enabled && redisTurns.pendingWrites(chat))throw new ApiException(409,"history_projection_pending");
        if(redisTurns!=null && redisTurns.enabled){
            var draft=redisTurns.draft(chat,store.number(row,"revision"));
            if(draft!=null && message.equals(draft.path("id").asText())){
                store.db.update("UPDATE app_chats SET revision=revision+1,detail_version=detail_version+1,updated_at=? WHERE id=?",Json.now(),chat);
                return;
            }
        }
        store.repairHistory(chat);
        int seq=store.number(store.one("SELECT * FROM app_messages WHERE id=? AND chat_id=?",message,chat),"seq");
        store.db.update("DELETE FROM app_messages WHERE chat_id=? AND seq>=?",chat,seq);
        store.db.update("UPDATE app_chats SET revision=revision+1,content_version=content_version+1,detail_version=detail_version+1,updated_at=? WHERE id=?",Json.now(),chat);
        if(store.history!=null)store.history.truncated(chat,seq);
        store.db.update("DELETE FROM app_snapshots WHERE chat_id=?",chat);
    }
    @Transactional ObjectNode copy(String actor,String parent,JsonNode requested,boolean standalone){
        var source=store.owned(actor,parent);
        store.repairHistory(parent);
        if(standalone && !store.flag(source,"temporary"))throw new ApiException(409,"source_not_temporary");
        List<Map<String,Object>> copies=new ArrayList<>();
        if(!requested.isArray() || requested.isEmpty() || requested.size()>24)throw new ApiException(422,"invalid_message_selection");
        Set<String> seen=new HashSet<>();
        for(JsonNode ref:requested){
            String id=Json.required(ref,"id",256);if(!seen.add(id))throw new ApiException(422,"duplicate_message");
            var row=store.one("SELECT * FROM app_messages WHERE id=? AND chat_id=?",id,parent);
            chats.verifyParts(actor,parent,json.read(store.str(row,"parts")));copies.add(row);
        }
        copies.sort(Comparator.comparingInt(row->store.number(row,"seq")));
        String id=Json.id();long now=Json.now();
        store.db.update("INSERT INTO app_chats(id,owner_id,title,weight_mode,created_at,updated_at,parent_chat_id) VALUES(?,?,?,?,?,?,?)",
            id,actor,standalone?"Selection chat":"Branch chat",store.str(source,"weight_mode"),now,now,standalone?null:parent);
        for(var message:copies)store.addMessage(id,Json.id(),store.str(message,"role"),json.read(store.str(message,"parts")),1);
        return store.chat(store.owned(actor,id));
    }
}
