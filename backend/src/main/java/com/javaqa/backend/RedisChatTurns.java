package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Redis accepts live turns. RocketMQ carries completed pairs to the SQL history projection. */
@Service
class RedisChatTurns {
    static final int MAX_EVENT_BYTES=1_048_576;
    static final String DRAFT_TITLE="New conversation";
    private static final String SCHEMA="redis-chat-turn-v1";
    private static final Duration WINDOW_TTL=Duration.ofMinutes(30);
    private static final Duration DRAFT_TTL=Duration.ofDays(1);
    private static final DefaultRedisScript<Long> START=script("""
        local owner=redis.call('GET',KEYS[1])
        if owner and string.sub(owner,1,#ARGV[1])==ARGV[1] then return 0 end
        if redis.call('EXISTS',KEYS[3])==1 or redis.call('EXISTS',KEYS[5])==1 then return -1 end
        if redis.call('LLEN',KEYS[4])>=100 then return -2 end
        redis.call('SET',KEYS[1],ARGV[2],'PX',ARGV[3])
        redis.call('SET',KEYS[2],ARGV[4],'PX',ARGV[5])
        return 1
        """);
    private static final DefaultRedisScript<Long> FINISH=script("""
        if redis.call('GET',KEYS[1])~=ARGV[1] then return 0 end
        redis.call('SET',KEYS[2],ARGV[2])
        redis.call('SET',KEYS[3],ARGV[3],'PX',ARGV[4])
        local count=redis.call('RPUSH',KEYS[4],KEYS[2])
        if count==1 then redis.call('ZADD',KEYS[5],0,ARGV[5]) end
        redis.call('DEL',KEYS[1],KEYS[6])
        return 1
        """);
    private static final DefaultRedisScript<Long> RELEASE=script("""
        if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) end
        return 0
        """);
    private static final DefaultRedisScript<Long> CLAIM=script("""
        local score=redis.call('ZSCORE',KEYS[1],ARGV[1])
        if not score or tonumber(score)>tonumber(ARGV[2]) then return 0 end
        redis.call('ZADD',KEYS[1],ARGV[3],ARGV[1])
        return 1
        """);
    private static final DefaultRedisScript<Long> ACK=script("""
        if redis.call('LINDEX',KEYS[1],0)~=KEYS[2] then return 0 end
        redis.call('LPOP',KEYS[1])
        redis.call('DEL',KEYS[2])
        redis.call('SET',KEYS[4],'1','PX',ARGV[2])
        if redis.call('LLEN',KEYS[1])==0 then
          redis.call('ZREM',KEYS[3],ARGV[1])
        else
          redis.call('ZADD',KEYS[3],0,ARGV[1])
        end
        return 1
        """);
    private static final DefaultRedisScript<Long> DELETE_CHAT=script("""
        for _,event in ipairs(redis.call('LRANGE',KEYS[1],0,99)) do redis.call('DEL',event) end
        redis.call('ZREM',KEYS[2],ARGV[1])
        return redis.call('DEL',KEYS[1],KEYS[3],KEYS[4],KEYS[5])
        """);

    final boolean enabled;
    private final StringRedisTemplate redis;
    private final Store store;
    private final Json json;
    private final TransactionTemplate transactions;
    private final String prefix;

    RedisChatTurns(StringRedisTemplate redis,Store store,Json json,PlatformTransactionManager manager,
                   ChatHistorySettings history,ChatCacheSettings cache,
                   @Value("${javaqa.chat-history.redis-turns-enabled:false}") boolean enabled){
        if(enabled && (!history.mode().equals("sync") || !history.rocketEnabled()))
            throw new IllegalArgumentException("redis_turns_require_sync_projection_and_rocket");
        this.enabled=enabled;this.redis=redis;this.store=store;this.json=json;
        this.transactions=new TransactionTemplate(manager);
        this.prefix=cache.namespace()+":{redis-chat-turns}:";
    }

    private static DefaultRedisScript<Long> script(String source){return new DefaultRedisScript<>(source,Long.class);}
    private String key(String kind,String id){return prefix+kind+":"+id;}
    private String lease(String chat){return key("lease",chat);}
    private String draft(String chat){return key("draft",chat);}
    private String queue(String chat){return key("queue",chat);}
    private String window(String chat,int revision){return key("window",chat+":"+revision);}
    private String event(String id){return key("event",id);}
    private String due(){return prefix+"due";}
    private String eventId(String chat,int revision,String message){return "rt-"+Json.hash(chat+"\n"+revision+"\n"+message).substring(0,60);}
    private String owner(int revision,String execution){return revision+":"+execution;}

    ObjectNode message(String id,String role,JsonNode parts){
        var row=json.object().put("id",id).put("role",role);
        row.set("parts",parts);return row;
    }

    void draft(String chat,int revision,String id,JsonNode parts){
        var value=message(id,"user",parts).put("revision",revision);
        redis.opsForValue().set(draft(chat),json.write(value),DRAFT_TTL);
        redis.opsForValue().set(window(chat,revision),"[]",WINDOW_TTL);
    }

    JsonNode draft(String chat,int revision){
        var value=read(draft(chat));
        return value!=null && value.path("revision").asInt()==revision?value:null;
    }

    /** Caller holds the SQL chat row lock. SQL is only used to seed a cold window. */
    ArrayNode history(String chat,int revision){
        JsonNode cached=read(window(chat,revision));
        if(cached instanceof ArrayNode rows)return rows;
        var pending=pending(chat);
        var rows=new ArrayList<>(store.db.queryForList("SELECT id,role,parts FROM app_messages WHERE chat_id=? ORDER BY seq DESC LIMIT 24",chat));
        Collections.reverse(rows);
        var history=new LinkedHashMap<String,JsonNode>();
        for(var row:rows)history.put(store.str(row,"id"),message(store.str(row,"id"),store.str(row,"role"),json.read(store.str(row,"parts"))));
        for(var item:pending)history.putIfAbsent(item.path("id").asText(),item);
        var tail=tail(new ArrayList<>(history.values()));
        redis.opsForValue().set(window(chat,revision),json.write(tail),WINDOW_TTL);
        return tail;
    }

    private ArrayNode tail(List<JsonNode> rows){
        var result=json.array();
        for(int i=Math.max(0,rows.size()-24);i<rows.size();i++){
            var row=rows.get(i);
            if("assistant".equals(row.path("role").asText())){
                var parts=json.array().add(json.object().put("type","text").put("text",ChatContextReader.text(row.path("parts"))));
                result.add(message(row.path("id").asText(),"assistant",parts));
            }else result.add(row);
        }
        return result;
    }

    void start(String chat,int revision,String execution,JsonNode question){
        String id=question.path("id").asText();
        var value=((ObjectNode)question.deepCopy()).put("revision",revision);
        String eventId=eventId(chat,revision,id);
        Long result=redis.execute(START,List.of(lease(chat),draft(chat),event(eventId),queue(chat),key("completed",eventId)),
            revision+":",owner(revision,execution),"240000",json.write(value),Long.toString(DRAFT_TTL.toMillis()));
        if(Long.valueOf(0).equals(result))throw new ApiException(409,"chat_busy");
        if(Long.valueOf(-1).equals(result))throw new ApiException(409,"answer_already_saved");
        if(Long.valueOf(-2).equals(result))throw new ApiException(503,"history_projection_pending");
        if(!Long.valueOf(1).equals(result))throw new ApiException(503,"chat_context_unavailable");
    }

    void complete(ChatService.Turn turn,ArrayNode answer){
        String chat=turn.chat(),id=eventId(chat,turn.revision(),turn.message());
        var question=message(turn.message(),"user",turn.parts());
        var response=message(turn.assistant(),"assistant",answer);
        var payload=json.object().put("schema",SCHEMA).put("event_id",id).put("chat_id",chat)
            .put("owner_id",turn.actor()).put("revision",turn.revision()).put("existing_user",turn.existingUser());
        payload.set("user",question);payload.set("assistant",response);
        String raw=json.write(payload);
        if(raw.getBytes(StandardCharsets.UTF_8).length>MAX_EVENT_BYTES)throw new ApiException(422,"history_turn_too_large");
        var rows=new ArrayList<JsonNode>();
        turn.redisHistory().forEach(rows::add);rows.add(question);rows.add(response);
        Long saved=redis.execute(FINISH,List.of(lease(chat),event(id),window(chat,turn.revision()),queue(chat),due(),draft(chat)),
            owner(turn.revision(),turn.execution()),raw,json.write(tail(rows)),Long.toString(WINDOW_TTL.toMillis()),chat);
        if(!Long.valueOf(1).equals(saved))throw new ApiException(409,"chat_changed");
    }

    void release(ChatService.Turn turn){
        redis.execute(RELEASE,List.of(lease(turn.chat())),owner(turn.revision(),turn.execution()));
    }

    boolean busy(String chat,int revision){
        String value=redis.opsForValue().get(lease(chat));
        return value!=null && value.startsWith(revision+":");
    }

    boolean pendingWrites(String chat){return Boolean.TRUE.equals(redis.hasKey(queue(chat)));}

    void delete(String chat,int revision){
        redis.execute(DELETE_CHAT,List.of(queue(chat),due(),lease(chat),draft(chat),window(chat,revision)),chat);
    }

    List<JsonNode> pending(String chat){
        var ids=redis.opsForList().range(queue(chat),0,99);
        if(ids==null || ids.isEmpty())return List.of();
        var bodies=redis.opsForValue().multiGet(ids);
        var rows=new ArrayList<JsonNode>();
        if(bodies!=null)for(String raw:bodies)if(raw!=null){
            var value=json.read(raw);
            rows.add(value.path("user"));rows.add(value.path("assistant"));
        }
        return rows;
    }

    private JsonNode read(String key){
        String raw=redis.opsForValue().get(key);
        return raw==null?null:json.read(raw);
    }

    void publish(ChatHistoryTransport wire)throws Exception{
        long now=Json.now();
        var ready=redis.opsForZSet().rangeByScore(due(),0,now,0,20);
        if(ready==null)return;
        for(String chat:ready){
            long attempt=Json.now();
            if(!Long.valueOf(1).equals(redis.execute(CLAIM,List.of(due()),chat,Long.toString(attempt),Long.toString(attempt+15000))))continue;
            String head=redis.opsForList().index(queue(chat),0);
            if(head==null)continue;
            String raw=redis.opsForValue().get(head);
            if(raw==null)throw new ApiException(503,"history_turn_missing");
            wire.sendTurn(chat,json.read(raw).path("event_id").asText(),raw);
            if(Json.now()-now>5000)break;
        }
    }

    void consume(String id,String raw){
        var value=json.read(raw);
        String chat=Json.required(value,"chat_id",200),actor=Json.required(value,"owner_id",200);
        var user=value.path("user");var assistant=value.path("assistant");
        String userId=Json.required(user,"id",200);
        int eventRevision=value.path("revision").asInt();
        if(!SCHEMA.equals(value.path("schema").asText()) || eventRevision<1 || !eventId(chat,eventRevision,userId).equals(id)
            || !(userId+":assistant").equals(assistant.path("id").asText())
            || !"user".equals(user.path("role").asText()) || !"assistant".equals(assistant.path("role").asText())
            || !user.path("parts").isArray() || !assistant.path("parts").isArray())
            throw new ApiException(409,"invalid_history_turn");
        transactions.executeWithoutResult(tx->{
            var chats=store.db.queryForList("SELECT * FROM app_chats WHERE id=? FOR UPDATE",chat);
            if(chats.isEmpty())return; // A deleted chat must never be recreated by redelivery.
            var row=chats.getFirst();
            if(!actor.equals(store.str(row,"owner_id")))throw new ApiException(409,"history_turn_owner_changed");
            if(!store.db.queryForList("SELECT event_id FROM app_chat_history_inbox WHERE event_id=?",id).isEmpty())return;
            if(!event(id).equals(redis.opsForList().index(queue(chat),0)) || !raw.equals(redis.opsForValue().get(event(id))))
                throw new ApiException(409,"history_turn_not_ready");
            int revision=store.number(row,"revision");
            if(eventRevision>revision)throw new ApiException(409,"history_turn_revision_changed");
            if(value.path("existing_user").asBoolean()){
                var existing=store.one("SELECT role,parts FROM app_messages WHERE id=? AND chat_id=?",userId,chat);
                if(!"user".equals(store.str(existing,"role")) || !json.read(store.str(existing,"parts")).equals(user.path("parts")))
                    throw new ApiException(409,"history_turn_user_changed");
            }else store.addMessage(chat,userId,"user",user.path("parts"),revision);
            store.addMessage(chat,assistant.path("id").asText(),"assistant",assistant.path("parts"),revision);
            String text=ChatContextReader.text(user.path("parts"));
            String title=text.substring(0,Math.min(80,text.length()));
            store.db.update("UPDATE app_chats SET updated_at=?,title=CASE WHEN title=? THEN ? ELSE title END WHERE id=?",Json.now(),DRAFT_TITLE,title,chat);
            store.db.update("INSERT INTO app_chat_history_inbox(event_id,applied_at) VALUES(?,?)",id,Json.now());
        });
        redis.execute(ACK,List.of(queue(chat),event(id),due(),key("completed",id)),chat,Long.toString(DRAFT_TTL.toMillis()));
    }
}
