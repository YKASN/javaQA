package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Single-Java identity metadata cache. Generations fence writes, including rollback and late loaders. */
@Component
class IdentityState {
    private static final String INCARNATION="local info=redis.call('INFO','server'); local run=string.match(info,'run_id:([^\\r\\n]+)'); ";
    private static final DefaultRedisScript<List> READ=new DefaultRedisScript<>(INCARNATION+"local out={run}; for i=3,#ARGV do local k=ARGV[1]..run..':'..ARGV[i]; local v=redis.call('GET',k); if v then redis.call('PEXPIRE',k,ARGV[2]); end; out[#out+1]=v or ''; end; return out",List.class);
    private static final DefaultRedisScript<Long> WRITE=new DefaultRedisScript<>(INCARNATION+"if run~=ARGV[2] then return 0 end; redis.call('SET',ARGV[1]..run..':'..ARGV[3],ARGV[4],'PX',ARGV[5]); return 1",Long.class);
    private static final Pattern TARGET=Pattern.compile("(?is)^\\s*(?:insert\\s+(?:ignore\\s+)?into|update|delete\\s+from)\\s+`?(app_users|app_chats)`?\\b");
    private static final Pattern ID_WHERE=Pattern.compile("(?is)\\bwhere\\s+`?id`?\\s*=\\s*\\?(?:\\s+and\\b|\\s*$)");
    final boolean enabled;
    @Value("${javaqa.identity-redis.request-memo-enabled:${CACHE_PATH_OPTIMIZED:true}}")
    boolean requestMemoEnabled=true;
    private record LocalEntry(List<Stamp> stamps,Map<String,Object> row) {}
    private final ThreadLocal<Map<String,LocalEntry>> requestMemo=new ThreadLocal<>();
    void beginRequest(){if(enabled && requestMemoEnabled)requestMemo.set(new HashMap<>());}
    void endRequest(){requestMemo.remove();}
    private final StringRedisTemplate redis;
    private final Json json;
    private final String prefix;
    private final long ttl;
    private final AtomicLong clock=new AtomicLong();
    private final ConcurrentHashMap<String,Generation> states=new ConcurrentHashMap<>();
    private static class Generation { long epoch; int pending; long used=Json.now(); Generation(long epoch){this.epoch=epoch;} }
    private record Stamp(String name,Generation state,long epoch) {}
    IdentityState(StringRedisTemplate redis,Json json,@Value("${javaqa.identity-redis.profiles-enabled:${javaqa.identity-redis.enabled:false}}") boolean enabled,
            @Value("${javaqa.identity-redis.namespace:javaqa:identity}") String namespace,
            @Value("${javaqa.identity-redis.profile-ttl-seconds:1800}") long ttlSeconds){
        this.redis=redis;this.json=json;this.enabled=enabled;this.prefix=namespace+":profiles:"+UUID.randomUUID()+":";
        this.ttl=Math.max(1,ttlSeconds)*1000;
    }
    private synchronized Stamp stamp(String name){
        var state=states.computeIfAbsent(name,k->new Generation(clock.incrementAndGet()));state.used=Json.now();
        return new Stamp(name,state,state.epoch);
    }
    private synchronized boolean current(List<Stamp> stamps){
        return stamps.stream().allMatch(s->states.get(s.name)==s.state && s.state.epoch==s.epoch && s.state.pending==0);
    }
    private String suffix(String table,String id,List<Stamp> stamps){return table+":"+stamps.get(0).epoch+":"+stamps.get(1).epoch+":"+Json.hash(id);}
    Map<String,Object> user(String id,Supplier<Map<String,Object>> loader){return read(List.of("app_users"),List.of(id),List.of(loader)).getFirst();}
    List<Map<String,Object>> owned(String actor,String chat,Supplier<Map<String,Object>> user,Supplier<Map<String,Object>> row){
        return read(List.of("app_users","app_chats"),List.of(actor,chat),List.of(user,row));
    }
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> read(List<String> tables,List<String> ids,List<Supplier<Map<String,Object>>> loaders){
        if(!enabled || TransactionSynchronizationManager.isActualTransactionActive())return loaders.stream().map(Supplier::get).toList();
        for(int attempt=0;attempt<3;attempt++){
            var stamps=new ArrayList<Stamp>();var suffixes=new ArrayList<String>();
            for(int i=0;i<tables.size();i++){
                var pair=List.of(stamp(tables.get(i)),stamp(tables.get(i)+":"+ids.get(i)));stamps.addAll(pair);
                suffixes.add(suffix(tables.get(i),ids.get(i),pair));
            }
            if(!current(stamps))return loaders.stream().map(Supplier::get).toList();
            var memo=requestMemo.get();
            if(memo!=null){
                var saved=new ArrayList<Map<String,Object>>();
                for(int i=0;i<tables.size();i++){
                    var entry=memo.get(tables.get(i)+":"+ids.get(i));
                    if(entry==null || !current(entry.stamps))break;
                    saved.add(entry.row);
                }
                if(saved.size()==tables.size() && current(stamps)){ContextTrace.measure("identity_request_hit",()->0);return saved;}
            }
            List<?> values;
            try{var args=new ArrayList<String>(List.of(prefix,Long.toString(ttl)));args.addAll(suffixes);values=ContextTrace.measure("identity_redis_read",()->redis.execute(READ,List.of(),args.toArray()));}
            catch(RuntimeException unavailable){return loaders.stream().map(Supplier::get).toList();}
            if(values==null || values.size()!=tables.size()+1)return loaders.stream().map(Supplier::get).toList();
            var result=new ArrayList<Map<String,Object>>();
            for(int i=0;i<tables.size();i++){
                Map<String,Object> row=null;String raw=Objects.toString(values.get(i+1),"");
                long decode=System.nanoTime();
                try{if(!raw.isEmpty()){row=json.mapper.readValue(raw,Map.class);if(!valid(tables.get(i),ids.get(i),row))row=null;}}
                catch(Exception invalid){row=null;}
                finally{ContextTrace.record("identity_decode",decode);}
                if(row==null){
                    row=loaders.get(i).get();
                    if(current(stamps))try{redis.execute(WRITE,List.of(),prefix,values.getFirst().toString(),suffixes.get(i),json.write(row),Long.toString(ttl));}catch(RuntimeException ignored){}
                }
                result.add(row);
            }
            if(current(stamps)){
                if(memo!=null)for(int i=0;i<tables.size();i++){
                    var immutable=Collections.unmodifiableMap(new LinkedHashMap<>(result.get(i)));
                    memo.put(tables.get(i)+":"+ids.get(i),new LocalEntry(List.copyOf(stamps.subList(i*2,i*2+2)),immutable));result.set(i,immutable);
                }
                return result;
            }
        }
        return loaders.stream().map(Supplier::get).toList();
    }
    private boolean valid(String table,String id,Map<String,Object> row){
        if(!id.equals(row.get("id")))return false;
        if(table.equals("app_users"))return row.get("role") instanceof String && bit(row.get("disabled"));
        return row.get("owner_id") instanceof String && row.get("revision") instanceof Number && bit(row.get("busy"));
    }
    private boolean bit(Object value){return value instanceof Boolean || value instanceof Number n && (n.intValue()==0 || n.intValue()==1);}
    /** Called before SQL; finish is registered after completion, never under a database/process lock. */
    Runnable beforeWrite(String sql,Object[] args){
        if(!enabled)return ()->{};
        var matcher=TARGET.matcher(sql);if(!matcher.find())return ()->{};
        String table=matcher.group(1).toLowerCase(Locale.ROOT),id=null;
        String masked=sql.replaceAll("'([^']|'')*'","''");
        var where=ID_WHERE.matcher(masked);
        if(!Pattern.compile("(?i)\\bor\\b|\\bset\\s+`?id`?\\s*=|,\\s*`?id`?\\s*=").matcher(masked).find() && where.find()){
            int index=(int)masked.substring(0,masked.indexOf('?',where.start())).chars().filter(c->c=='?').count();
            if(index<args.length && args[index]!=null)id=args[index].toString();
        }
        // Inserts and unknown/bulk predicates invalidate the table, including cold missing entities.
        String name=id==null?table:table+":"+id;Generation state;
        synchronized(this){state=stamp(name).state;state.pending++;state.epoch=clock.incrementAndGet();}
        Generation changed=state;
        Runnable finish=()->{synchronized(this){changed.pending--;changed.epoch=clock.incrementAndGet();changed.used=Json.now();}};
        if(TransactionSynchronizationManager.isSynchronizationActive()){
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCompletion(int status){finish.run();}});
            return ()->{};
        }
        return finish;
    }
    @Scheduled(fixedDelay=60000) synchronized void clean(){states.entrySet().removeIf(e->e.getValue().pending==0 && Json.now()-e.getValue().used>ttl);}
}
