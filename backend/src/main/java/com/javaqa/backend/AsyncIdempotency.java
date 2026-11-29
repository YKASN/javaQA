package com.javaqa.backend;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** A lossy optimization. Every hit is confirmed by the durable job state. */
@Component
class AsyncIdempotency {
    final AsyncSettings s;final StringRedisTemplate redis;final Json json;
    final LongAdder hits=new LongAdder(),failures=new LongAdder();
    AsyncIdempotency(AsyncSettings s,StringRedisTemplate redis,Json json){this.s=s;this.redis=redis;this.json=json;}
    String key(String id){return "javaqa:document-jobs:v3:"+id;}
    boolean completed(String id,String hash){if(s.redis)try{if(hash.equals(redis.opsForValue().get(key(id)+":done"))){hits.increment();return true;}}catch(RuntimeException e){failures.increment();}return false;}
    void running(AsyncJobs.Claim c){if(s.redis)try{redis.opsForValue().setIfAbsent(key(c.id())+":running",c.token(),Duration.ofMillis(s.leaseMs));}catch(RuntimeException e){failures.increment();}}
    void finish(AsyncJobs.Claim c,boolean success){if(s.redis)try{
        if(success)redis.opsForValue().set(key(c.id())+":done",Json.hash(json.write(c.input())),Duration.ofHours(24));
        redis.execute(new DefaultRedisScript<Long>("if redis.call('get',KEYS[1]) == ARGV[1] then return redis.call('del',KEYS[1]) else return 0 end",Long.class),List.of(key(c.id())+":running"),c.token());
    }catch(Exception e){failures.increment();}}
}
