package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
class VectorController {
    final VectorPersistence vectors;final SpaceAccess spaces;final CatalogController catalog;final Json json;final DataAccess access;final DocumentBuilds builds;final AsyncSettings async;
    VectorController(VectorPersistence vectors,SpaceAccess spaces,CatalogController catalog,Json json,DataAccess access,DocumentBuilds builds,AsyncSettings async){this.vectors=vectors;this.spaces=spaces;this.catalog=catalog;this.json=json;this.access=access;this.builds=builds;this.async=async;}
    private void legacyWrite(){if(async.kb || builds.store.db.queryForObject("SELECT COUNT(*) FROM app_kb_documents WHERE active_build_id<>''",Long.class)>0)throw new ApiException(409,"async_writer_required");}
    @PostMapping("/internal/persistence/vectors/{alias}/upsert") Object upsert(@PathVariable String alias,@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){catalog.authorize(token);legacyWrite();return vectors.upsert(alias,body);}
    @PostMapping("/internal/persistence/vectors/{alias}/delete") Object delete(@PathVariable String alias,@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){catalog.authorize(token);legacyWrite();return vectors.delete(alias,body);}
    @PostMapping("/internal/persistence/vectors/{alias}/initialize") Object initialize(@PathVariable String alias,@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){catalog.authorize(token);legacyWrite();vectors.initialize(alias,body.path("dimension").asInt());return Map.of("ready",true);}
    @GetMapping("/internal/persistence/vectors/{alias}/export") Object export(@PathVariable String alias,@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestParam(defaultValue="0") long offset){catalog.authorize(token);return vectors.export(alias,offset);}
    @PostMapping("/internal/python/data/vectors/{alias}/search") Object search(@PathVariable String alias,@RequestBody JsonNode body){
        String actor=Json.required(body,"user_id",200);access.check(actor);JsonNode filter=body.path("filters");
        var request=json.object();if(filter.has("doc_ids"))request.set("doc_ids",filter.path("doc_ids"));
        @SuppressWarnings("unchecked") var allowed=(List<String>)spaces.access(actor,request).get("allowed_doc_ids");
        return vectors.search(alias,body,builds.physical(allowed,body.path("builds")));
    }
}
