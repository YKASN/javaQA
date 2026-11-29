package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Java owns cache eligibility, list/select/fresh-get, contract identity and writes. */
@Service
class QuestionCacheService {
    private final QuestionTopKCache cache;private final SimulatorClient simulator;private final Json json;
    private final boolean enabled;private final String contract;
    QuestionCacheService(QuestionTopKCache cache,SimulatorClient simulator,Json json,
        @Value("${javaqa.question-cache.enabled:false}") boolean enabled,
        @Value("${javaqa.performance-test-enabled:false}") boolean performance,
        @Value("${javaqa.question-cache.epoch:}") String epoch){
        this.cache=cache;this.simulator=simulator;this.json=json;this.enabled=enabled&&performance;
        if(this.enabled && epoch.isBlank())throw new IllegalArgumentException("QUESTION_CACHE_EPOCH_required");
        contract=Json.hash("question-top5-space-id-v2:fast:hybrid:"+epoch);
    }
    JsonNode lookup(String actor,String query,int topK,boolean preparationOnly,long deadline){
        if(!enabled || preparationOnly || topK!=5)return null;
        var listing=json.node(cache.list(actor,contract));
        if(!listing.path("entries").isArray() || listing.path("entries").isEmpty())return null;
        String selected=simulator.select(query,listing,deadline);
        if(selected==null)return null;
        boolean listed=false;
        for(var entry:listing.path("entries"))if(selected.equals(entry.path("id").asText())){listed=true;break;}
        if(!listed)return null;
        var fresh=json.node(cache.get(actor,contract,selected));
        if(!"java".equals(fresh.path("authority").asText()) || !fresh.path("authorized").asBoolean())return null;
        JsonNode entry=fresh.path("entry");
        if(!QuestionTopKCache.valid(entry))return null;
        // Malformed serialized compute input is a miss, not a failed model request.
        for(var item:entry.path("top5")){
            for(String field:java.util.List.of("doc_id","chunk_id","title","content","retrieval_query","retrieval_mode"))
                if(!item.path(field).isTextual() || item.path(field).asText().isBlank())return null;
            if(!item.path("score").isNumber() || !Double.isFinite(item.path("score").asDouble())
                || item.path("score").asDouble()<0 || item.path("score").asDouble()>1)return null;
        }
        return entry.path("top5");
    }
    void put(String actor,String query,JsonNode evidence,int topK,boolean preparationOnly){
        if(!enabled || preparationOnly || topK!=5 || query.length()>2000 || evidence.isEmpty())return;
        var entry=json.object().put("schema","space-id-v2").put("id",Json.hash(contract+":"+query)).put("question",query);
        entry.set("top5",evidence);
        cache.put(actor,contract,entry);
    }
}
