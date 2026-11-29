package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.redisson.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Content only. Callers must authorize and obtain the current DB version before every read. */
@Service
class ChatCaches {
    final ChatCacheSettings settings;
    @org.springframework.beans.factory.annotation.Value("${javaqa.chat-cache.fast-read:${CACHE_PATH_OPTIMIZED:true}}")
    boolean fastRead=true;
    @org.springframework.beans.factory.annotation.Value("${javaqa.chat-cache.legacy-maintenance:false}")
    boolean legacyMaintenance;
    boolean usesLegacyMaintenance(){return legacyMaintenance;}
    private final StringRedisTemplate redis;private final Json json;private final ObjectProvider<RedissonClient> redisson;
    private final ConcurrentMap<String,CompletableFuture<JsonNode>> flights=new ConcurrentHashMap<>();
    private final Semaphore loads=new Semaphore(8,true);
    private final ConcurrentMap<String,LongAdder> counters=new ConcurrentHashMap<>();
    private static final DefaultRedisScript<Long> PUBLISH=new DefaultRedisScript<>("""
        if redis.call('GET',KEYS[3])~=ARGV[1] then return 0 end
        if ARGV[4]=='list' then
          redis.call('DEL',KEYS[1])
          for i=5,#ARGV do redis.call('RPUSH',KEYS[1],ARGV[i]) end
          if #ARGV>=5 then redis.call('PEXPIRE',KEYS[1],ARGV[3]) end
        else redis.call('SET',KEYS[1],ARGV[5],'PX',ARGV[3]) end
        redis.call('SET',KEYS[2],ARGV[2],'PX',ARGV[3]);redis.call('DEL',KEYS[3]);return 1
        """,Long.class);
    private static final DefaultRedisScript<Long> TOUCH=new DefaultRedisScript<>("""
        if redis.call('GET',KEYS[2])~=ARGV[1] then return 0 end
        redis.call('PEXPIRE',KEYS[1],ARGV[2]);redis.call('PEXPIRE',KEYS[2],ARGV[2]);return 1
        """,Long.class);
    private static final DefaultRedisScript<Long> MAINTAIN=new DefaultRedisScript<>("""
        if redis.call('GET',KEYS[2])~=ARGV[1] then return 0 end
        redis.call('PEXPIRE',KEYS[1],ARGV[2]);redis.call('PEXPIRE',KEYS[2],ARGV[2])
        if redis.call('LINDEX',KEYS[3],0)~=KEYS[1] then
          redis.call('LREM',KEYS[3],0,KEYS[1]);redis.call('LPUSH',KEYS[3],KEYS[1])
          while redis.call('LLEN',KEYS[3])>2 do
            local old=redis.call('RPOP',KEYS[3]);local a=redis.call('PTTL',old);local b=redis.call('PTTL',old..':meta')
            if a>60000 or a==-1 then redis.call('PEXPIRE',old,60000) end
            if b>60000 or b==-1 then redis.call('PEXPIRE',old..':meta',60000) end
          end
        end
        redis.call('EXPIRE',KEYS[3],ARGV[3]);return 1
        """,Long.class);
    private static final DefaultRedisScript<Long> CLEAN=new DefaultRedisScript<>("""
        if redis.call('GET',KEYS[2])==ARGV[1] then
          redis.call('UNLINK',KEYS[1],KEYS[2],KEYS[3]);return 1
        end;return 0
        """,Long.class);
    private static final DefaultRedisScript<Long> TRACK=new DefaultRedisScript<>("""
        redis.call('LREM',KEYS[1],0,ARGV[1]);redis.call('LPUSH',KEYS[1],ARGV[1])
        while redis.call('LLEN',KEYS[1])>2 do
          local old=redis.call('RPOP',KEYS[1]);local a=redis.call('PTTL',old);local b=redis.call('PTTL',old..':meta')
          if a>60000 or a==-1 then redis.call('PEXPIRE',old,60000) end
          if b>60000 or b==-1 then redis.call('PEXPIRE',old..':meta',60000) end
        end;redis.call('EXPIRE',KEYS[1],ARGV[2]);return 1
        """,Long.class);
    private static final DefaultRedisScript<List> FETCH_AND_MAINTAIN=new DefaultRedisScript<>("""
        local raw=redis.call('GET',KEYS[2]);if not raw then return {} end
        local ok,m=pcall(cjson.decode,raw)
        if not ok or m.schema~='chat-content-v2' then return {} end
        local hard=tonumber(m.hard_expires_at);local idle=tonumber(m.idle_seconds)
        if not hard or not idle then return {} end
        local left=hard-tonumber(ARGV[1]);if left<=0 then return {} end
        local data
        if ARGV[2]=='list' then
          data=redis.call('LRANGE',KEYS[1],0,63)
          if #data~=tonumber(m.count) then return {} end
          local size=0;for _,v in ipairs(data) do size=size+#v end
          if size>tonumber(ARGV[3]) then return {} end
        else data=redis.call('GET',KEYS[1]);if not data or #data>tonumber(ARGV[3]) then return {} end end
        local deadline=math.floor(math.min(hard,tonumber(ARGV[1])+math.max(1,idle*tonumber(ARGV[4]))*1000))
        redis.call('PEXPIREAT',KEYS[1],deadline);redis.call('PEXPIREAT',KEYS[2],deadline)
        if ARGV[5]=='group' then
          if redis.call('LINDEX',KEYS[3],0)~=KEYS[1] then
            redis.call('LREM',KEYS[3],0,KEYS[1]);redis.call('LPUSH',KEYS[3],KEYS[1])
            while redis.call('LLEN',KEYS[3])>2 do
              local old=redis.call('RPOP',KEYS[3]);local a=redis.call('PTTL',old);local b=redis.call('PTTL',old..':meta')
              if a>60000 or a==-1 then redis.call('PEXPIRE',old,60000) end
              if b>60000 or b==-1 then redis.call('PEXPIRE',old..':meta',60000) end
            end
          end
          redis.call('EXPIRE',KEYS[3],ARGV[6])
        end
        return {raw,data}
        """,List.class);
    ChatCaches(StringRedisTemplate redis,Json json,ChatCacheSettings settings,ObjectProvider<RedissonClient> redisson){
        this.redis=redis;this.json=json;this.settings=settings;this.redisson=redisson;
    }
    String key(String type,String identity){return settings.namespace()+":"+type+":"+Json.hash(identity);}
    String contextKey(String chat,int revision,long version){return key(fastRead?"context-text-v3":"context",chat+":"+revision+":"+version+":"+settings.windowMode()+":"+settings.rounds());}
    void count(String metric){counters.computeIfAbsent(metric,k->new LongAdder()).increment();}
    Map<String,Long> metrics(){var result=new TreeMap<String,Long>();counters.forEach((k,v)->result.put(k,v.sum()));return result;}
    JsonNode peek(String key,boolean list){return read(key,list,null);}
    void track(String group,String key){try{ContextTrace.measure("redis_track",()->redis.execute(TRACK,List.of(key("versions",group)),key,Integer.toString(settings.hardSeconds())));}catch(RuntimeException unavailable){count("version_cleanup_bypass");}}
    JsonNode get(String key,boolean list,Supplier<JsonNode> loader,int ttlSeconds){return get(key,list,loader,ttlSeconds,null);}
    JsonNode get(String key,boolean list,Supplier<JsonNode> loader,int ttlSeconds,String group){
        JsonNode hit=read(key,list,legacyMaintenance?null:group);if(hit!=null){if(legacyMaintenance && group!=null)track(group,key);count("hit");return hit;}
        count("miss");var mine=new CompletableFuture<JsonNode>();var running=flights.putIfAbsent(key,mine);
        if(running!=null){
            count("singleflight_wait");
            try{return running.get(1500,TimeUnit.MILLISECONDS).deepCopy();}
            catch(InterruptedException error){Thread.currentThread().interrupt();throw new ApiException(503,"cache_read_interrupted");}
            catch(ExecutionException error){if(error.getCause() instanceof RuntimeException cause)throw cause;throw new ApiException(503,"cache_read_failed");}
            catch(TimeoutException error){throw new ApiException(429,"cache_rebuild_busy");}
        }
        RLock lock=null;boolean locked=false,permit=false;String token=Json.id();boolean publish=false;
        try{
            try{
                var client=redisson.getIfAvailable();
                if(client!=null){lock=client.getLock(key+":lock");locked=lock.tryLock(50,2000,TimeUnit.MILLISECONDS);
                    if(!locked)throw new ApiException(429,"cache_rebuild_busy");}
                hit=read(key,list,legacyMaintenance?null:group); // Double-check after ownership, including another process's fill.
                if(hit!=null){if(legacyMaintenance && group!=null)track(group,key);mine.complete(hit);return hit.deepCopy();}
                redis.opsForValue().set(key+":claim",token,java.time.Duration.ofSeconds(2));publish=true;
            }catch(ApiException busy){throw busy;}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new ApiException(503,"cache_read_interrupted");}
            catch(RuntimeException unavailable){count("redis_bypass");}
            permit=loads.tryAcquire();if(!permit)throw new ApiException(429,"cache_origin_busy");
            count("origin_load");JsonNode value=loader.get();
            try{if(publish && (lock==null || lock.isHeldByCurrentThread()) && write(key,list,token,value,ttlSeconds) && group!=null)track(group,key);}
            catch(RuntimeException unavailable){count("redis_write_bypass");}
            mine.complete(value);return value.deepCopy();
        }catch(RuntimeException error){mine.completeExceptionally(error);throw error;}
        finally{
            if(permit)loads.release();
            if(locked)try{if(lock.isHeldByCurrentThread())lock.unlock();}catch(RuntimeException lost){count("lock_lost");}
            flights.remove(key,mine);
        }
    }
    private JsonNode read(String key,boolean list,String group){
        if(fastRead && !legacyMaintenance)return readAtomic(key,list,group);
        try{
            var results=ContextTrace.measure("redis_fetch",()->redis.executePipelined((RedisCallback<Object>)connection->{
                if(list)connection.listCommands().lRange(bytes(key),0,63);else connection.stringCommands().get(bytes(key));
                connection.stringCommands().get(bytes(key+":meta"));return null;
            }));
            count("pipeline_read");
            if(results.size()!=2 || !(results.get(1) instanceof String metaRaw))return null;
            long decodeStart=System.nanoTime();
            JsonNode meta=json.read(metaRaw);long remaining=meta.path("hard_expires_at").asLong()-Json.now();
            if(!meta.path("schema").asText().equals("chat-content-v2") || remaining<=0)return null;
            JsonNode value;
            if(list){
                if(!(results.get(0) instanceof List<?> entries) || entries.size()!=meta.path("count").asInt(-1))return null;
                var array=json.array();int size=0;for(Object entry:entries){if(!(entry instanceof String raw))return null;size+=bytes(raw).length;if(size>settings.maxBytes())return null;array.add(json.read(raw));}value=array;
            }else{if(!(results.get(0) instanceof String raw) || bytes(raw).length>settings.maxBytes())return null;value=json.read(raw);}
            if(!Json.hash(json.write(value)).equals(meta.path("digest").asText())){count("corrupt");return null;}
            ContextTrace.record("redis_decode_digest",decodeStart);
            String ttl=Long.toString(Math.min(remaining,jitter(meta.path("idle_seconds").asInt(1))*1000L));
            if(group==null)ContextTrace.measure("redis_touch",()->redis.execute(TOUCH,List.of(key,key+":meta"),metaRaw,ttl));
            else ContextTrace.measure("redis_maintenance",()->redis.execute(MAINTAIN,List.of(key,key+":meta",key("versions",group)),metaRaw,ttl,Integer.toString(settings.hardSeconds())));
            count("maintenance_roundtrip");
            return value;
        }catch(RuntimeException unavailable){count("redis_read_bypass");count("redis_read_failure_"+readFailure(unavailable));return null;}
    }
    private JsonNode readAtomic(String key,boolean list,String group){
        try{
            var result=ContextTrace.measure("redis_fetch_maintain",()->redis.execute(FETCH_AND_MAINTAIN,
                List.of(key,key+":meta",group==null?key+":unused":key("versions",group)),Long.toString(Json.now()),list?"list":"json",
                Integer.toString(settings.maxBytes()),Double.toString(ThreadLocalRandom.current().nextDouble(.8,1.2)),group==null?"none":"group",Integer.toString(settings.hardSeconds())));
            count("atomic_read");if(result==null || result.size()!=2 || !(result.getFirst() instanceof String raw))return null;
            long start=System.nanoTime();var meta=json.read(raw);JsonNode value;
            if(!meta.path("schema").asText().equals("chat-content-v2") || meta.path("hard_expires_at").asLong()<=Json.now())return null;
            if(list){
                if(!(result.get(1) instanceof List<?> entries) || entries.size()!=meta.path("count").asInt(-1) || entries.size()>63)return null;
                var array=json.array();int size=0;
                for(Object entry:entries){if(!(entry instanceof String text))return null;size+=bytes(text).length;if(size>settings.maxBytes())return null;array.add(json.read(text));}value=array;
            }else{if(!(result.get(1) instanceof String text) || bytes(text).length>settings.maxBytes())return null;value=json.read(text);}
            if(!Json.hash(json.write(value)).equals(meta.path("digest").asText())){count("corrupt");return null;}
            ContextTrace.record("redis_decode_digest",start);return value;
        }catch(RuntimeException unavailable){count("redis_read_bypass");count("redis_read_failure_"+readFailure(unavailable));return null;}
    }
    private static String readFailure(Throwable error){
        String category="other";
        for(int i=0;error!=null && i<10;i++,error=error.getCause()){
            String name=error.getClass().getSimpleName().toLowerCase(Locale.ROOT);
            if(name.contains("timeout"))return "timeout";
            if(name.contains("connection"))category="connection";
            if(error instanceof ApiException)category="invalid_content";
        }
        return category;
    }
    private boolean write(String key,boolean list,String token,JsonNode value,int ttlSeconds){
        try{
            String raw=json.write(value);if(bytes(raw).length>settings.maxBytes() || list && (!value.isArray() || value.size()>63)){count("oversize_bypass");return false;}
            long hard=Json.now()+settings.hardSeconds()*1000L;
            var meta=json.object().put("schema","chat-content-v2").put("hard_expires_at",hard).put("idle_seconds",ttlSeconds).put("digest",Json.hash(raw)).put("count",list?value.size():1);
            var args=new ArrayList<String>(List.of(token,json.write(meta),Long.toString(Math.min(settings.hardSeconds(),jitter(ttlSeconds))*1000L),list?"list":"json"));
            if(list)value.forEach(item->args.add(json.write(item)));else args.add(raw);
            Long saved=redis.execute(PUBLISH,List.of(key,key+":meta",key+":claim"),args.toArray());count(Long.valueOf(1).equals(saved)?"published":"stale_builder");return Long.valueOf(1).equals(saved);
        }catch(RuntimeException unavailable){count("redis_write_bypass");return false;}
    }
    boolean absent(String actor,String type,String id){
        if(!settings.negativeEnabled())return false;
        try{return "absent".equals(redis.opsForValue().get(key("negative",actor+":"+type+":"+id)));}catch(RuntimeException error){return false;}
    }
    void absentConfirmed(String actor,String type,String id){
        if(settings.negativeEnabled())try{redis.opsForValue().set(key("negative",actor+":"+type+":"+id),"absent",java.time.Duration.ofSeconds(ThreadLocalRandom.current().nextInt(5,16)));}catch(RuntimeException ignored){}
    }
    void forgetAbsent(String actor,String type,String id){
        if(settings.negativeEnabled())try{redis.delete(key("negative",actor+":"+type+":"+id));}catch(RuntimeException ignored){}
    }
    @Scheduled(scheduler="chatMaintenanceScheduler",fixedDelayString="${javaqa.chat-cache.cleanup-ms:300000}")
    void clean(){
        if(!settings.contextEnabled() && !settings.detailEnabled() && !settings.metadataEnabled())return;
        try(var cursor=redis.scan(ScanOptions.scanOptions().match(settings.namespace()+":*:meta").count(100).build())){
            int seen=0;while(cursor.hasNext() && seen++<200){String metaKey=cursor.next(),key=metaKey.substring(0,metaKey.length()-5);
                String raw=redis.opsForValue().get(metaKey);if(raw==null)continue;
                var meta=json.read(raw);Long ttl=redis.getExpire(metaKey,TimeUnit.MILLISECONDS);
                if(meta.path("hard_expires_at").asLong()<=Json.now() || Long.valueOf(-1).equals(ttl))
                    redis.execute(CLEAN,List.of(key,metaKey,key+":claim"),raw);
            }
        }catch(RuntimeException unavailable){count("cleanup_bypass");}
    }
    private static byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private static int jitter(int seconds){return Math.max(1,(int)(seconds*ThreadLocalRandom.current().nextDouble(.8,1.2)));}
}
