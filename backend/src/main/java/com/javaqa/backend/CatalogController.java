package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

/** Maintenance only: requires BOTH the internal-service token and a separate publisher token. */
@RestController
@RequestMapping("/internal/python/catalog")
class CatalogController {
    private final SpaceAccess spaces;private final String key;private final AsyncSettings async;private final MyBatisDatabase db;
    CatalogController(SpaceAccess spaces,@Value("${javaqa.catalog-token:}") String key,AsyncSettings async,MyBatisDatabase db){this.spaces=spaces;this.key=key;this.async=async;this.db=db;}
    private void legacyWrite(){if(async.kb||db.queryForObject("SELECT COUNT(*) FROM app_kb_documents WHERE active_build_id<>''",Long.class)>0)throw new ApiException(409,"async_writer_required");}
    void authorize(String supplied){
        if(key.length()<32)throw new ApiException(503,"catalog_maintenance_not_configured");
        if(supplied==null || !MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))throw new ApiException(403,"catalog_maintenance_forbidden");
    }
    @PostMapping("/grants") Object grants(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){authorize(token);return spaces.grants(body);}
    @PostMapping("/permissions-changed") Object permissionsChanged(@RequestHeader(value="X-Catalog-Token",required=false) String token){authorize(token);spaces.permissionsChanged();return java.util.Map.of("refreshed",true);}
    @PostMapping("/stage") Object stage(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){authorize(token);legacyWrite();return spaces.stage(body);}
    @PostMapping("/commit") Object commit(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){authorize(token);legacyWrite();return spaces.commit(body);}
    @PostMapping("/deactivate") Object deactivate(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){authorize(token);legacyWrite();return spaces.deactivate(body);}
}
