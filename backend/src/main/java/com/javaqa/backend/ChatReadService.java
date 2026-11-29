package com.javaqa.backend;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class ChatReadService {
    private final Store store;private final Json json;private final ChatCaches caches;private final ChatBloomShadow bloom;
    @org.springframework.beans.factory.annotation.Autowired RedisChatTurns redisTurns;
    ChatReadService(Store store,Json json,ChatCaches caches,ChatBloomShadow bloom){this.store=store;this.json=json;this.caches=caches;this.bloom=bloom;}
    private Map<String,Object> visible(String actor,String chat){
        store.user(actor);
        if(chat.length()>200)throw new ApiException(404,"resource_not_found");
        if(caches.absent(actor,"chat",chat))throw new ApiException(404,"resource_not_found");
        var rows=store.db.queryForList("SELECT * FROM app_chats WHERE id=? AND (owner_id=? OR visibility='public')",chat,actor);
        if(rows.isEmpty()){
            if(store.db.queryForList("SELECT id FROM app_chats WHERE id=?",chat).isEmpty())caches.absentConfirmed(actor,"chat",chat);
            throw new ApiException(404,"resource_not_found");
        }
        bloom.observe("chat",chat);return rows.getFirst();
    }
    ObjectNode get(String actor,String chat){
        for(int attempt=0;attempt<2;attempt++){
            var row=visible(actor,chat);String version=row.get("revision")+":"+row.get("detail_version");
            java.util.function.Supplier<com.fasterxml.jackson.databind.JsonNode> loader=()->json.node(store.messages(chat).stream().map(store::message).toList());
            var messages=redisTurns.enabled?redisMessages(actor,chat,row)
                :caches.settings.detailEnabled()?caches.get(caches.key("detail",chat+":"+version),false,loader,60,"detail:"+chat):loader.get();
            var current=visible(actor,chat);
            if(!version.equals(current.get("revision")+":"+current.get("detail_version")))continue;
            ObjectNode result=store.chat(current);result.put("isOwner",store.str(current,"owner_id").equals(actor));result.set("messages",messages);return result;
        }
        throw new ApiException(409,"chat_changed");
    }

    private com.fasterxml.jackson.databind.JsonNode redisMessages(String actor,String chat,Map<String,Object> row){
        var draft=store.str(row,"owner_id").equals(actor)?redisTurns.draft(chat,store.number(row,"revision")):null;
        var pending=new ArrayList<>(redisTurns.pending(chat));
        var messages=json.array();var seen=new HashSet<String>();int sequence=0;
        // A turn removed from the pending queue is already durable in SQL.
        for(var message:store.messages(chat)){
            messages.add(store.message(message));seen.add(store.str(message,"id"));
            sequence=store.number(message,"seq");
        }
        if(draft!=null)pending.add(draft);
        for(var message:pending)if(seen.add(message.path("id").asText())){
            var view=json.object().put("id",message.path("id").asText()).put("role",message.path("role").asText())
                .put("sequence",++sequence).put("isFavorite",false);
            view.set("parts",message.path("parts"));messages.add(view);
        }
        return messages;
    }
}
