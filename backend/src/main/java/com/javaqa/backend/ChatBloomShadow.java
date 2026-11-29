package com.javaqa.backend;

import java.time.Duration;
import org.redisson.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Deliberately advisory. Missing/evicted/incomplete filters can NEVER deny a business read. */
@Service
class ChatBloomShadow {
    private final MyBatisDatabase db;private final ChatCaches caches;private final ObjectProvider<RedissonClient> client;
    private final String generation=Json.id();private String cursor="";private int family=0;
    ChatBloomShadow(MyBatisDatabase db,ChatCaches caches,ObjectProvider<RedissonClient> client){this.db=db;this.caches=caches;this.client=client;}
    private RBloomFilter<String> filter(String type){
        var redis=client.getIfAvailable();if(redis==null)return null;
        RBloomFilter<String> filter=redis.getBloomFilter(caches.settings.namespace()+":bloom:"+generation+":"+type);
        filter.tryInit(100000,0.01);filter.expire(Duration.ofHours(2));return filter;
    }
    void observe(String type,String id){
        if(!caches.settings.bloomMode().equals("shadow"))return;
        try{var filter=filter(type);if(filter!=null){caches.count(filter.contains(id)?"bloom_possible":"bloom_shadow_negative_existing");filter.add(id);}}
        catch(RuntimeException unavailable){caches.count("bloom_bypass");}
    }
    @Scheduled(scheduler="chatMaintenanceScheduler",fixedDelayString="${javaqa.chat-cache.bloom-step-ms:30000}")
    void seed(){
        if(!caches.settings.bloomMode().equals("shadow"))return;
        String type=family==0?"chat":"document",table=family==0?"app_chats":"app_document_sources",id=family==0?"id":"doc_id";
        try{
            var filter=filter(type);if(filter==null)return;
            var rows=db.queryForList("SELECT "+id+" FROM "+table+" WHERE "+id+">? ORDER BY "+id+" LIMIT 200",cursor);
            for(var row:rows){cursor=row.get(id).toString();filter.add(cursor);}
            if(rows.size()<200){cursor="";family=1-family;}
        }catch(RuntimeException unavailable){caches.count("bloom_seed_bypass");}
    }
}
