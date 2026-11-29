package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.http.*;
import java.security.Principal;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
class ChatController {
    private final Store store;private final Json json;private final ChatService chats;private final ChatOperations operations;private final ChatReadService reads;
    ChatController(Store store,Json json,ChatService chats,ChatOperations operations,ChatReadService reads){this.store=store;this.json=json;this.chats=chats;this.operations=operations;this.reads=reads;}
    @GetMapping("/api/chats") Object list(Principal actor){return store.db.queryForList("SELECT * FROM app_chats WHERE owner_id=? AND temporary=FALSE ORDER BY updated_at DESC",actor.getName()).stream().map(store::chat).toList();}
    @PostMapping("/api/chats") Object create(Principal actor,@RequestBody JsonNode body){return chats.create(actor.getName(),body,false);}
    @GetMapping("/api/chats/{id}") Object get(Principal actor,@PathVariable String id){
        return reads.get(actor.getName(),id);
    }
    @PostMapping(value="/api/chats/{id}",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<StreamingResponseBody> ask(Principal actor,@PathVariable String id,@RequestBody JsonNode body,HttpServletRequest request){
        ChatService.Turn turn=chats.prepare(actor.getName(),id,body,request.getSession(false));
        return stream(turn,false);
    }
    ResponseEntity<StreamingResponseBody> stream(ChatService.Turn turn,boolean temporary){
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).header("Cache-Control","no-store").header("X-Accel-Buffering","no")
            .header("x-vercel-ai-ui-message-stream","v1").body(output->{
                if(temporary)chats.frame(output,Map.of("type","data-temp-chat","data",Map.of("chatId",turn.chat(),"messageIds",List.of(turn.message()))));
                chats.execute(turn,output);
            });
    }
    @PostMapping(value="/api/chats/temp-ask",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<StreamingResponseBody> temporary(Principal actor,@RequestBody ObjectNode body,HttpServletRequest request){
        String chat=Json.text(body,"tempChatId","");
        if(chat.isBlank()){
            store.owned(actor.getName(),Json.required(body,"sourceChatId",200));
            JsonNode messages=body.path("messages");if(!messages.isArray() || messages.isEmpty())throw new ApiException(422,"invalid_messages");
            ObjectNode last=messages.get(messages.size()-1).deepCopy();String question=chats.text(last.path("parts"));
            String selected=Json.text(body,"selectedText","");if(selected.length()>16000)throw new ApiException(422,"selection_too_long");
            String query=question+(selected.isBlank()?"":"\nSelected text supplied as question context:\n"+selected);
            ObjectNode created=chats.create(actor.getName(),json.object().put("input",query).put("weight_mode","fast"),true);chat=created.path("id").asText();
            var initial=reads.get(actor.getName(),chat).path("messages").get(0);
            last.put("id",initial.path("id").asText());last.set("parts",initial.path("parts"));
            ArrayNode replacement=json.array();replacement.add(last);body.set("messages",replacement);
        } else if(!store.flag(store.owned(actor.getName(),chat),"temporary"))throw new ApiException(409,"source_not_temporary");
        return stream(chats.prepare(actor.getName(),chat,body,request.getSession(false)),true);
    }
    @PostMapping("/api/chats/save-standalone") Object save(Principal actor,@RequestBody JsonNode body){return Map.of("chat",operations.copy(actor.getName(),Json.required(body,"sourceChatId",200),body.path("messages"),true));}
    @PostMapping("/api/chats/{id}/branch") Object branch(Principal actor,@PathVariable String id,@RequestBody JsonNode body){
        JsonNode requested=body.path("messages");
        if(!requested.isArray() || requested.isEmpty()){
            String message=Json.text(body,"parentMessageId","");
            if(message.isBlank())throw new ApiException(422,"source_message_required");
            requested=json.array().add(json.object().put("id",message));
        }
        return Map.of("branchChat",operations.copy(actor.getName(),id,requested,false));
    }
    @DeleteMapping("/api/chats/{id}") Object delete(Principal actor,@PathVariable String id){operations.delete(actor.getName(),id);return Map.of("deleted",true);}
    @PostMapping("/api/chats/{id}/cancel") Object cancel(Principal actor,@PathVariable String id){operations.cancel(actor.getName(),id);return Map.of("cancelled",true);}
    @PatchMapping("/api/chats/title/{id}") Object title(Principal actor,@PathVariable String id,@RequestBody JsonNode body){String value=Json.required(body,"title",500);operations.mutate(actor.getName(),id,"title",value);return Map.of("title",value);}
    @PatchMapping("/api/chats/visibility/{id}") Object visibility(Principal actor,@PathVariable String id,@RequestBody JsonNode body){String value=Json.required(body,"visibility",20);if(!List.of("private","public").contains(value))throw new ApiException(422,"invalid_visibility");operations.mutate(actor.getName(),id,"visibility",value);return Map.of("visibility",value);}
    @PatchMapping("/api/chats/{id}/mode") Object mode(Principal actor,@PathVariable String id,@RequestBody JsonNode body){String value=Json.required(body,"weightMode",20);if(!List.of("fast","thinking","auto").contains(value))throw new ApiException(422,"invalid_mode");operations.mutate(actor.getName(),id,"weight_mode",value);return Map.of("weightMode",value);}
    @DeleteMapping("/api/chats/messages/{id}") Object truncate(Principal actor,@PathVariable String id,@RequestBody JsonNode body){operations.truncate(actor.getName(),id,Json.required(body,"chatId",200));return Map.of("deleted",true);}
    @GetMapping("/api/chats/favorites") Object favorites(Principal actor){
        List<ObjectNode> result=new ArrayList<>();
        for(var chat:store.db.queryForList("SELECT * FROM app_chats WHERE owner_id=? AND temporary=FALSE ORDER BY updated_at DESC",actor.getName())){
            var messages=store.messages(store.str(chat,"id")).stream().filter(row->store.flag(row,"is_favorite")).map(store::message).toList();
            if(!messages.isEmpty()){ObjectNode view=store.chat(chat);view.set("favoriteMessages",json.node(messages));result.add(view);}
        }
        return result;
    }
    @PostMapping("/api/messages/{id}/feedback") @Transactional Object feedback(Principal actor,@PathVariable String id,@RequestBody JsonNode body){
        var message=store.messageRow(id);store.owned(actor.getName(),store.str(message,"chat_id"));
        if(body.has("isFavorite")){if(!body.path("isFavorite").isBoolean())throw new ApiException(422,"invalid_favorite");store.db.update("UPDATE app_messages SET is_favorite=? WHERE id=?",body.path("isFavorite").asBoolean(),id);}
        if(body.has("suggestionText")){String text=Json.text(body,"suggestionText","");if(text.length()>5000)throw new ApiException(422,"suggestion_too_long");store.db.update("UPDATE app_messages SET suggestion=? WHERE id=?",text,id);}
        store.db.update("UPDATE app_chats SET detail_version=detail_version+1 WHERE id=?",store.str(message,"chat_id"));
        return Map.of("status","ok");
    }
    @GetMapping("/api/chats/votes/{id}") Object votes(Principal actor,@PathVariable String id){
        store.owned(actor.getName(),id);return store.db.queryForList("SELECT * FROM app_votes WHERE chat_id=?",id).stream().map(row->Map.of("chatId",id,"messageId",store.str(row,"message_id"),"isUpvoted",store.flag(row,"is_upvoted"))).toList();
    }
    @PostMapping("/api/chats/votes/{id}") @Transactional Object vote(Principal actor,@PathVariable String id,@RequestBody JsonNode body){
        store.owned(actor.getName(),id);store.repairHistory(id);String message=Json.required(body,"messageId",256);store.one("SELECT id FROM app_messages WHERE id=? AND chat_id=?",message,id);
        if(body.has("isUpvoted") && !body.path("isUpvoted").isBoolean())throw new ApiException(422,"invalid_vote");
        store.db.update("DELETE FROM app_votes WHERE chat_id=? AND message_id=?",id,message);
        if(body.has("isUpvoted"))store.db.update("INSERT INTO app_votes(chat_id,message_id,is_upvoted) VALUES(?,?,?)",id,message,body.path("isUpvoted").asBoolean());return Map.of("success",true);
    }
}
