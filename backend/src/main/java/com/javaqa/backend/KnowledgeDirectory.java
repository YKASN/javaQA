package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;

/** Metadata cache, with a fresh explicit site/space and active-document filter on every use. */
@Service
class KnowledgeDirectory {
    private final Store store;private final SpaceAccess spaces;private final ChatCaches caches;private final Json json;private final ChatBloomShadow bloom;
    KnowledgeDirectory(Store store,SpaceAccess spaces,ChatCaches caches,Json json,ChatBloomShadow bloom){this.store=store;this.spaces=spaces;this.caches=caches;this.json=json;this.bloom=bloom;}
    List<Map<String,Object>> documents(String actor){
        if(!caches.settings.metadataEnabled())return spaces.documents(actor);
        for(int attempt=0;attempt<2;attempt++){
            String scope=json.write(spaces.readableSpaces(actor));long version=version();
            JsonNode cached=caches.get(caches.key("directory",scope+":"+version),false,()->json.node(spaces.documents(actor)),60);
            if(!cached.isArray())throw new ApiException(500,"invalid_directory_cache");
            var result=new ArrayList<Map<String,Object>>();
            for(int start=0;start<cached.size();start+=500){
                var ids=json.array();int end=Math.min(cached.size(),start+500);
                for(int i=start;i<end;i++)ids.add(cached.get(i).path("doc_id").asText());
                var request=json.object();request.set("doc_ids",ids);var current=json.node(spaces.access(actor,request)).path("sources");
                for(int i=start;i<end;i++){
                    var entry=cached.get(i);String id=entry.path("doc_id").asText();var authorized=current.path(id);
                    if(!authorized.isMissingNode() && entry.path("site").asText().equals(authorized.path("site").asText())
                            && entry.path("space_id").asText().equals(authorized.path("space_id").asText())){
                        @SuppressWarnings("unchecked") var row=(Map<String,Object>)json.mapper.convertValue(entry,Map.class);result.add(row);bloom.observe("document",id);
                    }
                }
            }
            store.user(actor);
            if(version==version() && scope.equals(json.write(spaces.readableSpaces(actor))))return result;
        }
        throw new ApiException(409,"catalog_changed");
    }
    private long version(){return store.db.queryForObject("SELECT catalog_version FROM app_chat_cache_state WHERE id=1",Long.class);}
}
