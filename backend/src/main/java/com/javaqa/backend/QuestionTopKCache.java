package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/** Temporary evidence, never answers or positive authorization decisions. */
@Service
class QuestionTopKCache {
    private final StringRedisTemplate redis; private final Json json; private final boolean enabled;
    private final String namespace;
    private final SpaceAccess access;
    private static final DefaultRedisScript<Long> APPEND=new DefaultRedisScript<>(
        "redis.call('LPUSH',KEYS[1],ARGV[1]);redis.call('LTRIM',KEYS[1],0,19);redis.call('EXPIRE',KEYS[1],300);return 1",Long.class);
    QuestionTopKCache(StringRedisTemplate redis,Json json,
            @Value("${javaqa.question-cache.enabled:false}") boolean enabled,
            @Value("${javaqa.performance-test-enabled:false}") boolean performance,
            @Value("${javaqa.question-cache.namespace:javaqa:questions:v1}") String namespace,
            SpaceAccess access){
        if(!namespace.matches("javaqa:[A-Za-z0-9:_-]{1,100}"))throw new IllegalArgumentException("invalid_question_cache_namespace");
        this.redis=redis;this.json=json;this.enabled=enabled&&performance;this.namespace=namespace;
        this.access=access;
    }
    private String key(String actor,String contract){
        if(!contract.matches("[a-f0-9]{64}"))throw new ApiException(422,"invalid_question_cache_contract");
        return namespace+":"+contract;
    }
    Object list(String actor,String contract){
        var full=read(actor,contract);var projected=new ArrayList<Object>();
        for(var entry:full)projected.add(Map.of("id",entry.path("id").asText(),"question",entry.path("question").asText(),"spaces",entry.path("spaces")));
        return Map.of("entries",projected,"authority","java","allowed_spaces",access.readableSpaces(actor));
    }
    Object get(String actor,String contract,String id){
        if(!id.matches("[a-f0-9]{64}"))throw new ApiException(422,"invalid_question_cache_id");
        for(var entry:read(actor,contract))if(id.equals(entry.path("id").asText()))return Map.of("entry",entry,"authority","java","authorized",true);
        return Map.of("authority","java","authorized",false);
    }
    private List<JsonNode> read(String actor,String contract){
        String key=key(actor,contract);if(!enabled)return List.of();
        var candidates=new ArrayList<JsonNode>();
        try{
            var rows=redis.opsForList().range(key,0,19);
            if(rows!=null)for(String row:rows){
                if(row.length()>262144)continue;
                try{var entry=json.read(row);if(entry.path("expires_at").asLong()>System.currentTimeMillis() && valid(entry)
                    && entry.path("spaces").isArray() && !entry.path("spaces").isEmpty())candidates.add(entry);}
                catch(RuntimeException malformed){/* Corrupt entries are misses, not authority. */}
            }
        }catch(RuntimeException unavailable){return List.of();}
        if(candidates.isEmpty())return List.of();
        // One current Java metadata query for the bounded list. Authority errors
        // escape instead of being swallowed as Redis outages.
        var ids=new LinkedHashSet<String>();for(var entry:candidates)for(var e:entry.path("top5"))ids.add(e.path("doc_id").asText());
        var request=json.object();request.set("doc_ids",json.node(ids));
        var resolved=json.node(access.access(actor,request)).path("sources");
        var entries=new ArrayList<JsonNode>();
        for(var entry:candidates){var current=sourceSpaces(entry,resolved);if(current!=null && current.equals(entry.path("spaces")))entries.add(entry);}
        return entries;
    }
    static boolean valid(JsonNode entry){
        if(entry==null || !entry.isObject() || !entry.path("schema").asText().equals("space-id-v2") || !entry.path("id").asText().matches("[a-f0-9]{64}")
            || !entry.path("question").isTextual() || entry.path("question").asText().isBlank()
            || entry.path("question").asText().length()>2000 || !entry.path("top5").isArray()
            || entry.path("top5").size()<1 || entry.path("top5").size()>5)return false;
        for(var evidence:entry.path("top5"))if(!evidence.isObject()
            || !evidence.path("source_type").asText("knowledge").equals("knowledge")
            || !evidence.path("doc_id").isTextual() || evidence.path("doc_id").asText().isBlank()
            || !evidence.path("content_hash").asText().matches("[a-f0-9]{64}")
            || evidence.path("source_version").isNull() || evidence.path("source_version").isMissingNode())return false;
        return true;
    }
    private JsonNode sourceSpaces(JsonNode entry,JsonNode resolved){
        var spaces=json.array();var seen=new HashSet<String>();
        for(var e:entry.path("top5")){
            var source=resolved.path(e.path("doc_id").asText());
            String site=source.path("site").asText(),space=source.path("space_id").asText();
            if(site.isBlank() || !space.matches("[1-9][0-9]*"))return null;
            if(seen.add(site+"/"+space))spaces.addObject().put("site",site).put("space_id",space);
        }
        return spaces;
    }
    Object put(String actor,String contract,JsonNode entry){
        String key=key(actor,contract);if(!valid(entry))throw new ApiException(422,"invalid_question_cache_entry");
        var stored=json.object().put("schema","space-id-v2").put("id",entry.path("id").asText()).put("question",entry.path("question").asText());
        stored.set("top5",entry.path("top5"));
        if(!enabled)return Map.of("stored",false);
        var ids=new LinkedHashSet<String>();for(var e:entry.path("top5"))ids.add(e.path("doc_id").asText());
        var request=json.object();request.set("doc_ids",json.node(ids));
        var resolved=json.node(access.access(actor,request)).path("sources");
        var spaces=sourceSpaces(entry,resolved);if(spaces==null)return Map.of("stored",false);
        stored.set("spaces",spaces);
        stored.put("expires_at",System.currentTimeMillis()+300000);
        String raw=json.write(stored);if(raw.getBytes(StandardCharsets.UTF_8).length>262144)throw new ApiException(422,"question_cache_entry_too_large");
        try{redis.execute(APPEND,List.of(key),raw);return Map.of("stored",true);}
        catch(RuntimeException unavailable){return Map.of("stored",false);}
    }
}
