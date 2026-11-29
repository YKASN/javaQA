package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** Maintenance writes require a separate publisher token; ordinary reads retain live Java identity/space checks. */
@RestController
class PersistenceController {
    final PersistenceService data;final SpaceAccess spaces;final CatalogController catalog;final Json json;final DataAccess access;
    final PersistenceMapper mapper;final Store store;final DocumentBuilds builds;final AsyncSettings async;
    PersistenceController(PersistenceService data,SpaceAccess spaces,CatalogController catalog,Json json,DataAccess access,PersistenceMapper mapper,Store store,DocumentBuilds builds,AsyncSettings async){this.data=data;this.spaces=spaces;this.catalog=catalog;this.json=json;this.access=access;this.mapper=mapper;this.store=store;this.builds=builds;this.async=async;}
    @PostMapping("/internal/persistence/documents") Object save(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){catalog.authorize(token);if(async.kb || store.db.queryForObject("SELECT COUNT(*) FROM app_kb_documents WHERE active_build_id<>''",Long.class)>0)throw new ApiException(409,"async_writer_required");return data.save(body);}
    @GetMapping("/internal/persistence/documents") Object export(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestParam(defaultValue="") String after,@RequestParam(defaultValue="100") int limit){
        catalog.authorize(token);if(limit<1 || limit>100)throw new ApiException(422,"invalid_limit");
        return Map.of("documents",mapper.documents(after,limit).stream().map(row->Map.of("document",json.read(store.str(row,"payload")),"revision",row.get("revision"))).toList());
    }
    @GetMapping("/internal/persistence/documents/{id}") Object publisherGet(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String id){
        catalog.authorize(token);var row=mapper.document(PersistenceService.id(id));if(row==null)throw new ApiException(404,"document_not_found");
        return Map.of("document",json.read(store.str(row,"payload")),"revision",row.get("revision"));
    }
    @GetMapping("/internal/python/data/documents/{id}") Object get(@PathVariable String id,@RequestParam String user_id,@RequestParam(required=false) String build_id){
        access.check(user_id);
        id=PersistenceService.id(id);
        var allowed=(List<?>)spaces.access(user_id,json.object().set("doc_ids",json.node(List.of(id)))).get("allowed_doc_ids");
        if(!allowed.contains(id))throw new ApiException(404,"document_not_found");
        var row=builds.selected(id,build_id);
        return Map.of("document",json.read(store.str(row,"payload")),"revision",row.getOrDefault("revision",0));
    }
    @GetMapping("/internal/python/data/revision") Object revision(@RequestParam String user_id){access.check(user_id);return Map.of("revision",mapper.revision());}
    @GetMapping("/internal/python/data/status") Object status(){return Map.of("database","available","revision",mapper.revision());}
    // Internal token + enabled/bound execution required. This is a shared compute read model, not employee output.
    @GetMapping("/internal/python/data/lexical/shared") Object sharedLexical(@RequestParam String user_id,@RequestParam long revision,
            @RequestParam(defaultValue="") String after_doc,@RequestParam(defaultValue="") String after_chunk){
        access.check(user_id);return data.sharedLexical(revision,after_doc,after_chunk);
    }
    @GetMapping("/internal/python/data/catalog") Object directory(@RequestParam String user_id){access.check(user_id);return Map.of("documents",spaces.documents(user_id));}
    @GetMapping("/internal/python/data/lexical") Object lexical(@RequestParam String user_id,@RequestParam(defaultValue="") String after_doc,@RequestParam(defaultValue="") String after_chunk){
        access.check(user_id);
        @SuppressWarnings("unchecked") var allowed=(List<String>)spaces.access(user_id,json.object()).get("allowed_doc_ids");
        if(allowed.isEmpty())return Map.of("rows",List.of(),"revision",mapper.revision(),"after_doc","","after_chunk","","done",true);
        var rows=mapper.chunks(after_doc,after_chunk,500,allowed);
        var visible=rows.stream().map(row->json.read(store.str(row,"payload"))).toList();
        var last=rows.isEmpty()?Map.<String,Object>of():rows.getLast();
        return Map.of("rows",visible,"revision",mapper.revision(),"after_doc",last.getOrDefault("doc_id",""),"after_chunk",last.getOrDefault("chunk_id",""),"done",rows.size()<500);
    }
    @PostMapping("/internal/python/data/lexical/snapshot") Object snapshot(@RequestBody JsonNode body){
        String actor=Json.required(body,"user_id",200);access.check(actor);
        @SuppressWarnings("unchecked") var allowed=(List<String>)spaces.access(actor,json.object().set("doc_ids",body.path("doc_ids"))).get("allowed_doc_ids");
        return builds.lexical(body,allowed);
    }
    @PutMapping("/internal/persistence/objects/{namespace}/{key}") Object put(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String namespace,@PathVariable String key,@RequestBody JsonNode body){catalog.authorize(token);return data.object(namespace,key,body);}
    @GetMapping("/internal/persistence/objects/{namespace}/{key}") Object object(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String namespace,@PathVariable String key){
        catalog.authorize(token);if(!Set.of("static","checkpoint","legacy-import","configuration").contains(namespace))throw new ApiException(422,"invalid_namespace");
        var row=mapper.object(namespace,key);if(row==null)throw new ApiException(404,"object_not_found");return Map.of("value",json.read(store.str(row,"payload")),"revision",row.get("revision"));
    }
    @GetMapping("/internal/python/data/static/{key}") Object resource(@PathVariable String key){
        var row=mapper.object("static",key);return row==null?Map.of("found",false):Map.of("found",true,"payload",store.str(row,"payload"),"content_hash",store.str(row,"content_hash"),"revision",row.get("revision"));
    }
    @PutMapping("/internal/persistence/blobs/{key}") Object binary(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String key,jakarta.servlet.http.HttpServletRequest request)throws java.io.IOException{
        catalog.authorize(token);if(request.getContentLengthLong()>50*1024*1024)throw new ApiException(413,"binary_object_too_large");
        byte[] content=request.getInputStream().readNBytes(50*1024*1024+1);
        String metadata=request.getHeader("X-Object-Metadata-B64");
        if(metadata==null)metadata="{}";
        else try{metadata=new String(Base64.getUrlDecoder().decode(metadata),java.nio.charset.StandardCharsets.UTF_8);json.read(metadata);}catch(Exception error){throw new ApiException(422,"invalid_binary_metadata");}
        return data.binary(key,content,metadata);
    }
    @GetMapping("/internal/persistence/blobs/{key}") Object binaryHead(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String key){catalog.authorize(token);var row=mapper.binaryHead(key);if(row==null)throw new ApiException(404,"binary_object_not_found");return row;}
}
