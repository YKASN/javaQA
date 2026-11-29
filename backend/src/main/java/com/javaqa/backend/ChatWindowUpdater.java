package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.springframework.stereotype.Service;

/** Publish only committed server-authored rows; never read a body or project history on the write path. */
@Service
class ChatWindowUpdater {
    private final ChatCaches caches;private final Json json;
    ChatWindowUpdater(ChatCaches caches,Json json){this.caches=caches;this.json=json;}
    String key(String chat,int revision,long version){
        return caches.contextKey(chat,revision,version);
    }
    void committed(String chat,int revision,long previousVersion,JsonNode message){
        if(!caches.settings.contextEnabled())return;
        try{
            // Migrated chats also start at version 0; only sequence 1 proves a new empty chat.
            boolean empty=previousVersion==0 && message.path("seq").asInt()==1;
            JsonNode previous=empty?json.array():caches.peek(key(chat,revision,previousVersion),true);
            if(previous==null || !previous.isArray()){caches.count("window_update_miss");return;}
            ArrayNode next=previous.deepCopy();
            for(JsonNode row:next)if(row.path("id").asText().equals(message.path("id").asText()))return;
            next.add(caches.fastRead?ChatContextReader.compact(json,message):message);
            ArrayNode bounded=trim(next,caches.settings);
            String key=key(chat,revision,previousVersion+1);
            caches.get(key,true,()->bounded,caches.settings.idleSeconds(),"context:"+chat);
            caches.count("window_update");
        }catch(RuntimeException unavailable){caches.count("window_update_bypass");}
    }
    static ArrayNode trim(ArrayNode rows,ChatCacheSettings settings){
        int from=Math.max(0,rows.size()-24);
        if(settings.windowMode().equals("rounds")){
            int users=0;from=0;
            for(int i=rows.size()-1;i>=0;i--)if(rows.get(i).path("role").asText().equals("user") && ++users>settings.rounds()+1){from=i+1;break;}
        }
        ArrayNode result=rows.arrayNode();for(int i=from;i<rows.size();i++)result.add(rows.get(i));return result;
    }
}
