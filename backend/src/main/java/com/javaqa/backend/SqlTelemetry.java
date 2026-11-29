package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Fixed dimensions only. Timings overlap and must not be added into request latency. */
@Component
class SqlTelemetry {
    private static final long[] LIMITS_US={100,500,1000,5000,10000,50000,100000,500000,1000000,5000000};
    private static final List<String> OPERATIONS=List.of("select","insert","update","delete","merge","ddl","other");
    private static final Map<String,Pattern> TABLES;
    static {
        var tables=new LinkedHashMap<String,Pattern>();
        for(String name:List.of("space_grants","document_sources","users","chats","messages","attachments","batches","revisions","preferences","sso_nonces","snapshots","votes","document_grants"))
            tables.put(name,Pattern.compile("\\bapp_"+name+"\\b",Pattern.CASE_INSENSITIVE));
        TABLES=Collections.unmodifiableMap(tables);
    }
    private final Map<String,Counter> counters;
    SqlTelemetry(){
        var values=new LinkedHashMap<String,Counter>();
        for(String name:List.of("connection.acquire","connection.hold","transaction.commit","transaction.rollback"))values.put(name,new Counter());
        for(String operation:OPERATIONS){
            for(String table:TABLES.keySet())values.put(operation+"."+table,new Counter());
            values.put(operation+".other",new Counter());
        }
        counters=Collections.unmodifiableMap(values);
    }
    static String category(String sql){
        if(sql==null)return "other.other";
        String trimmed=sql.stripLeading().toLowerCase(Locale.ROOT);
        String first=trimmed.split("\\s+",2)[0];
        String operation=OPERATIONS.contains(first)?first:List.of("create","alter","drop").contains(first)?"ddl":"other";
        for(var entry:TABLES.entrySet())if(entry.getValue().matcher(sql).find())return operation+"."+entry.getKey();
        return operation+".other";
    }
    long begin(String category){Counter counter=counters.get(category);counter.started.increment();counter.peak.accumulateAndGet(counter.active.incrementAndGet(),Math::max);return System.nanoTime();}
    void end(String category,long start,boolean failed){
        Counter counter=counters.get(category);long elapsed=Math.max(0,System.nanoTime()-start);
        counter.nanos.add(elapsed);counter.maximum.accumulateAndGet(elapsed,Math::max);
        if(failed)counter.failures.increment();
        int bucket=0;while(bucket<LIMITS_US.length && elapsed>LIMITS_US[bucket]*1000)bucket++;
        counter.buckets[bucket].increment();counter.completed.increment();counter.active.decrementAndGet();
    }
    Map<String,Object> snapshot(){
        var result=new LinkedHashMap<String,Object>();
        counters.forEach((key,c)->{if(c.started.sum()>0){
            var buckets=new LinkedHashMap<String,Long>();
            for(int i=0;i<c.buckets.length;i++)buckets.put(i<LIMITS_US.length?Long.toString(LIMITS_US[i]):"overflow",c.buckets[i].sum());
            long done=c.completed.sum();
            result.put(key,Map.of("started",c.started.sum(),"completed",done,"failures",c.failures.sum(),"active",c.active.get(),"active_peak",c.peak.get(),"total_ms",c.nanos.sum()/1_000_000.0,"mean_ms",done==0?0:c.nanos.sum()/1_000_000.0/done,"max_ms",c.maximum.get()/1_000_000.0,"duration_bucket_us",buckets));
        }});
        return Map.of("scope","process-cumulative-overlapping-intervals","histogram","noncumulative-bucket-upper-bound-microseconds","sql_scope","JDBC execute only; excludes result-set traversal and statement preparation","categories",result);
    }
    private static class Counter {
        final LongAdder started=new LongAdder(),completed=new LongAdder(),failures=new LongAdder(),nanos=new LongAdder();
        final AtomicInteger active=new AtomicInteger(),peak=new AtomicInteger();final AtomicLong maximum=new AtomicLong();
        final LongAdder[] buckets=new LongAdder[LIMITS_US.length+1];
        Counter(){Arrays.setAll(buckets,i->new LongAdder());}
    }
}
