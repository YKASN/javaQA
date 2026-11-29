package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.web.bind.annotation.*;

/** Signed content only; this namespace never stores source grants. Existing live checks are mandatory. */
@RestController
class DataCacheController {
    final StringRedisTemplate redis;
    DataCacheController(StringRedisTemplate redis){this.redis=redis;}
    @PostMapping("/internal/python/data/cache") Object cache(@RequestBody JsonNode body){
        String logical=Json.required(body,"key",512),key="javaqa:data-cache:v1:"+Json.hash(logical);
        return switch(Json.required(body,"operation",16)){
            case "get"->{String value=redis.opsForValue().get(key);yield value==null?Map.of("found",false):Map.of("found",true,"value",value);}
            case "set"->{String value=Json.required(body,"value",524288);long ttl=body.path("ttl_ms").asLong();
                if(ttl<1 || ttl>86400000)throw new ApiException(422,"invalid_cache_ttl");
                if(body.path("nx").asBoolean())yield Map.of("stored",Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key,value,Duration.ofMillis(ttl))));
                redis.opsForValue().set(key,value,Duration.ofMillis(ttl));yield Map.of("stored",true);}
            case "delete"->Map.of("deleted",Boolean.TRUE.equals(redis.delete(key))?1:0);
            case "release"->{var script=new DefaultRedisScript<Long>("if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) end return 0",Long.class);
                yield Map.of("deleted",Optional.ofNullable(redis.execute(script,List.of(key),Json.required(body,"expected",256))).orElse(0L));}
            default->throw new ApiException(422,"invalid_cache_operation");
        };
    }
}
