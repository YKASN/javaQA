package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class ChatContextReader {
    private final Store store;private final ChatCaches caches;private final Json json;
    ChatContextReader(Store store,ChatCaches caches,Json json){this.store=store;this.caches=caches;this.json=json;}
    /** Cache only the model's text projection, with chat/sequence binding and a separate format key. */
    List<Map<String,Object>> forModel(String actor,String chat,int currentSequence){
        if(!caches.fastRead || !caches.settings.contextEnabled())return read(actor,chat,currentSequence);
        for(int attempt=0;attempt<2;attempt++){
            var state=ContextTrace.measure("window_owner_before",()->store.owned(actor,chat));String version=version(state);
            String key=caches.contextKey(chat,store.number(state,"revision"),((Number)state.get("content_version")).longValue());
            var value=caches.get(key,true,()->ContextTrace.measure("window_sql_to_text",()->{
                var array=json.array();for(var row:load(chat))array.add(compact(json,json.node(row)));return array;
            }),caches.settings.idleSeconds(),"context:"+chat);
            var latest=ContextTrace.measure("window_owner_after",()->store.owned(actor,chat));
            if(!version.equals(version(latest)))continue;
            if(!value.isArray() || value.size()>63)throw new ApiException(500,"invalid_context_window");
            long start=System.nanoTime();var result=new ArrayList<Map<String,Object>>();
            for(JsonNode row:value){
                if(!chat.equals(row.path("chat_id").asText()) || !row.path("seq").canConvertToInt()
                    || !row.path("id").isTextual() || !row.path("role").isTextual() || !row.path("text").isTextual())throw new ApiException(500,"invalid_context_window");
                result.add(Map.of("id",row.path("id").asText(),"chat_id",chat,"seq",row.path("seq").asInt(),"role",row.path("role").asText(),"context_text",row.path("text").asText()));
            }
            ContextTrace.record("window_to_text",start);return select(result,currentSequence);
        }
        throw new ApiException(409,"chat_changed");
    }
    static JsonNode compact(Json json,JsonNode row){
        var parts=row.path("parts");if(parts.isTextual())parts=json.read(parts.asText());
        return json.object().put("id",row.path("id").asText()).put("chat_id",row.path("chat_id").asText())
            .put("seq",row.path("seq").asInt()).put("role",row.path("role").asText()).put("text",text(parts));
    }
    static String text(JsonNode parts){StringBuilder result=new StringBuilder();if(parts.isArray())parts.forEach(part->{if("text".equals(part.path("type").asText()))result.append(part.path("text").asText());});return result.toString();}
    List<Map<String,Object>> read(String actor,String chat,int currentSequence){
        for(int attempt=0;attempt<2;attempt++){
            var state=ContextTrace.measure("window_owner_before",()->store.owned(actor,chat));String version=version(state);
            String key=caches.key("context",chat+":"+version+":"+caches.settings.windowMode()+":"+caches.settings.rounds());
            java.util.function.Supplier<JsonNode> load=()->ContextTrace.measure("window_sql_to_json",()->json.node(load(chat)));
            JsonNode value=caches.settings.contextEnabled()?caches.get(key,true,load,caches.settings.idleSeconds(),"context:"+chat):load.get();
            var latest=ContextTrace.measure("window_owner_after",()->store.owned(actor,chat));
            if(version.equals(version(latest))){
                if(!value.isArray() || value.size()>63)throw new ApiException(500,"invalid_context_window");
                long convertStart=System.nanoTime();var result=new ArrayList<Map<String,Object>>();
                for(JsonNode row:value){
                    if(!chat.equals(row.path("chat_id").asText()) || !row.path("seq").canConvertToInt())throw new ApiException(500,"invalid_context_window");
                    @SuppressWarnings("unchecked") var mapped=(Map<String,Object>)json.mapper.convertValue(row,Map.class);result.add(mapped);
                }
                ContextTrace.record("window_to_maps",convertStart);
                return select(result,currentSequence);
            }
        }
        throw new ApiException(409,"chat_changed");
    }
    private List<Map<String,Object>> select(List<Map<String,Object>> result,int currentSequence){
        if(caches.settings.windowMode().equals("rounds")){
            var starts=result.stream().filter(r->store.str(r,"role").equals("user") && store.number(r,"seq")<currentSequence).map(r->store.number(r,"seq")).toList();
            if(starts.isEmpty())return List.of();int first=starts.get(Math.max(0,starts.size()-caches.settings.rounds()));
            result.removeIf(r->store.number(r,"seq")<first || store.number(r,"seq")>=currentSequence);
        }
        return result;
    }
    private List<Map<String,Object>> load(String chat){
        caches.count("context_sql_load");
        store.repairHistory(chat);
        if(caches.settings.windowMode().equals("messages")){
            // Preserve the original last-24-including-current contract, without loading all history.
            var rows=new ArrayList<>(store.db.queryForList("SELECT * FROM app_messages WHERE chat_id=? ORDER BY seq DESC LIMIT 24",chat));
            Collections.reverse(rows);return rows;
        }
        var users=store.db.queryForList("SELECT seq FROM app_messages WHERE chat_id=? AND role='user' ORDER BY seq DESC LIMIT ?",chat,caches.settings.rounds()+1);
        if(users.isEmpty())return List.of();
        int first=store.number(users.getLast(),"seq");
        var rows=store.db.queryForList("SELECT * FROM app_messages WHERE chat_id=? AND seq>=? ORDER BY seq LIMIT 64",chat,first);
        if(rows.size()>63)throw new ApiException(409,"invalid_context_window");return rows;
    }
    private String version(Map<String,Object> state){return state.get("revision")+":"+state.get("content_version");}
}
