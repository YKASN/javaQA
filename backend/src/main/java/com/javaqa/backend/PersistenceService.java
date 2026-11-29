package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PersistenceService {
    final PersistenceMapper mapper;final Store store;final Json json;final SpaceAccess spaces;
    PersistenceService(PersistenceMapper mapper,Store store,Json json,SpaceAccess spaces){this.mapper=mapper;this.store=store;this.json=json;this.spaces=spaces;}
    static String id(String value){if(value==null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))throw new ApiException(422,"invalid_doc_id");return value;}
    /** Trusted compute bootstrap, never a user-facing search/export. Scope is applied to every index read in Python. */
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    Object sharedLexical(long expected,String afterDoc,String afterChunk){
        long revision=mapper.revision();
        if(expected<0)throw new ApiException(422,"lexical_revision_required");
        if(expected!=revision)throw new ApiException(409,"lexical_revision_changed");
        var page=mapper.sharedChunks(afterDoc,afterChunk);
        var rows=page.stream().map(row->{
            ObjectNode value=((ObjectNode)json.read(store.str(row,"payload"))).deepCopy();
            value.put("_lexical_build_id",store.str(row,"build_id"));return value;
        }).toList();
        var last=page.isEmpty()?Map.<String,Object>of():page.getLast();
        return Map.of("rows",rows,"revision",revision,"after_doc",last.getOrDefault("doc_id",""),
            "after_chunk",last.getOrDefault("chunk_id",""),"done",page.size()<500);
    }
    @Transactional
    Object save(JsonNode request){
        var document=request.path("document");String id=id(Json.required(document,"doc_id",128));
        if(!document.isObject() || json.write(document).length()>16*1024*1024)throw new ApiException(413,"document_too_large");
        String payload=json.write(document),hash=Json.hash(payload);
        // Serialize publication and index-revision updates without holding a lock during computation.
        store.db.queryForObject("SELECT revision FROM app_persistence_state WHERE id=1 FOR UPDATE",Long.class);
        var previous=mapper.document(id);
        if(previous!=null && hash.equals(store.str(previous,"content_hash")))return Map.of("revision",store.number(previous,"revision"),"content_hash",hash);
        long expected=request.path("expected_revision").asLong(-1);
        boolean active=document.path("active_version").asBoolean(true);
        if(previous==null){
            if(expected>0)throw new ApiException(409,"document_revision_changed");
            mapper.insertDocument(id,payload,hash,active,Json.now());
        } else {
            long revision=((Number)previous.get("revision")).longValue();
            if(expected!=revision)throw new ApiException(409,"document_revision_changed");
            if(mapper.updateDocument(id,payload,hash,active,revision,Json.now())!=1)throw new ApiException(409,"document_revision_changed");
        }
        mapper.clearChunks(id);
        var lexical=request.path("lexical_rows");
        if(!lexical.isArray() || lexical.size()>20000 || lexical.size()!=document.path("chunks").size())throw new ApiException(422,"invalid_lexical_rows");
        Set<String> keys=new HashSet<>();
        for(JsonNode row:lexical){
            String chunk=Json.required(row,"chunk_id",256);
            if(!keys.add(chunk) || !id.equals(row.path("doc_id").asText()))throw new ApiException(422,"invalid_chunk_identity");
            mapper.chunk(id,chunk,row.path("chunk_index").asInt(),json.write(row),Json.text(row,"index_text",Json.text(row,"text","")));
        }
        mapper.changed();
        return Map.of("revision",previous==null?1:((Number)previous.get("revision")).longValue()+1,"content_hash",hash);
    }
    @Transactional
    Object object(String namespace,String key,JsonNode request){
        if(!Set.of("static","checkpoint","legacy-import","configuration").contains(namespace) || !key.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw new ApiException(422,"invalid_object_key");
        if(namespace.equals("configuration")){
            if(!key.equals("department-access"))throw new ApiException(422,"invalid_configuration_key");
            DepartmentAccess.validated(request.path("value"));
        }
        String payload=json.write(request.path("value")),hash=Json.hash(payload);
        if(payload.length()>16*1024*1024)throw new ApiException(413,"object_too_large");
        store.db.queryForObject("SELECT revision FROM app_persistence_state WHERE id=1 FOR UPDATE",Long.class);
        var previous=mapper.object(namespace,key);
        if(previous!=null && request.path("only_missing").asBoolean(false))return Map.of("stored",false);
        if(previous!=null && hash.equals(store.str(previous,"content_hash")))return Map.of("stored",true);
        if(previous==null)mapper.objectInsert(namespace,key,payload,hash);
        else if(mapper.objectUpdate(namespace,key,payload,hash,((Number)previous.get("revision")).longValue())!=1)throw new ApiException(409,"object_revision_changed");
        if(namespace.equals("configuration"))org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
            @Override public void afterCommit(){spaces.permissionsChanged();}
        });
        return Map.of("stored",true);
    }
    @Transactional
    Object binary(String key,byte[] content,String metadata){
        if(!key.matches("[a-z]+:[a-f0-9]{64}") || content.length>50*1024*1024 || metadata.length()>16000)throw new ApiException(422,"invalid_binary_object");
        store.db.queryForObject("SELECT revision FROM app_persistence_state WHERE id=1 FOR UPDATE",Long.class);
        String hash=Json.hash(content);var previous=mapper.binaryHead(key);
        if(previous!=null){if(!hash.equals(store.str(previous,"content_hash")))throw new ApiException(409,"binary_object_changed");return Map.of("stored",false,"sha256",hash,"size_bytes",content.length);}
        mapper.binaryInsert(key,content,hash,content.length,metadata);return Map.of("stored",true,"sha256",hash,"size_bytes",content.length);
    }
}
