package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class DocumentBuilds {
    final AsyncJobs jobs;final Store store;final Json json;final AsyncSettings settings;
    final PersistenceService data;final PersistenceMapper mapper;final VectorPersistence vectors;final CatalogMapper catalog;
    final org.springframework.transaction.support.TransactionTemplate reads;
    DocumentBuilds(AsyncJobs jobs,Store store,Json json,AsyncSettings settings,PersistenceService data,PersistenceMapper mapper,VectorPersistence vectors,CatalogMapper catalog){
        this.jobs=jobs;this.store=store;this.json=json;this.settings=settings;this.data=data;this.mapper=mapper;this.vectors=vectors;this.catalog=catalog;
        reads=new org.springframework.transaction.support.TransactionTemplate(Objects.requireNonNull(jobs.tx.getTransactionManager()));reads.setReadOnly(true);reads.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }
    Map<String,String> snapshot(List<String> docs){
        var result=new TreeMap<String,String>();
        for(String doc:docs)result.put(doc,doc);
        if(docs.isEmpty())return result;
        var rows=store.db.queryForList("SELECT doc_id,active_build_id FROM app_kb_documents WHERE active=TRUE AND doc_id IN ("+String.join(",",Collections.nCopies(docs.size(),"?"))+")",docs.toArray());
        for(var row:rows){String build=AsyncJobs.s(row,"active_build_id");if(!build.isEmpty())result.put(AsyncJobs.s(row,"doc_id"),build);}
        return result;
    }
    Map<String,Object> selected(String doc,String build){
        var row=mapper.document(doc);if(row==null||!store.flag(row,"active"))throw new ApiException(404,"document_not_found");
        String current=store.str(row,"active_build_id");if(current==null||current.isEmpty())current=doc;
        if(build==null)build=current;
        var old=store.db.queryForList("SELECT b.payload,b.lexical_rows,b.build_id,b.published FROM app_kb_builds b JOIN app_document_sources s ON b.doc_id=s.doc_id WHERE b.doc_id=? AND b.build_id=? AND b.published=TRUE AND s.active=TRUE AND b.site=s.site AND b.space_id=s.space_id",doc,build);
        if(!old.isEmpty())return old.getFirst();
        if(build.equals(doc)&&current.equals(doc))return row;
        throw new ApiException(409,"publication_snapshot_unavailable");
    }
    List<String> physical(List<String> allowed,JsonNode requested){
        var current=snapshot(allowed);var result=new ArrayList<String>();
        for(String doc:allowed){String build=requested.has(doc)?Json.required(requested,doc,128):current.get(doc);
            if(!build.equals(current.get(doc)) && store.db.queryForObject("SELECT COUNT(*) FROM app_kb_builds b JOIN app_document_sources s ON b.doc_id=s.doc_id WHERE b.doc_id=? AND b.build_id=? AND b.published=TRUE AND s.active=TRUE AND b.site=s.site AND b.space_id=s.space_id",Long.class,doc,build)!=1)
                throw new ApiException(409,"publication_snapshot_unavailable");
            result.add(build);}
        return result;
    }
    Object lexical(JsonNode body,List<String> allowed){
        return reads.execute(t->lexicalPage(body,allowed));
    }
    private Object lexicalPage(JsonNode body,List<String> allowed){
        String afterDoc=Json.text(body,"after_doc",""),afterChunk=Json.text(body,"after_chunk","");
        var snapshot=body.path("builds");var rows=new ArrayList<JsonNode>();String lastDoc="",lastChunk="";
        outer:for(String doc:new TreeSet<>(allowed)){
            if(doc.compareTo(afterDoc)<0)continue;
            var selected=selected(doc,snapshot.has(doc)?Json.required(snapshot,doc,128):null);
            JsonNode chunks;
            if(selected.containsKey("lexical_rows"))chunks=json.read(store.str(selected,"lexical_rows"));
            else chunks=json.node(store.db.queryForList("SELECT payload FROM app_kb_chunks WHERE doc_id=? ORDER BY chunk_id",doc).stream().map(r->json.read(store.str(r,"payload"))).toList());
            var sorted=new ArrayList<JsonNode>();chunks.forEach(sorted::add);sorted.sort(Comparator.comparing(v->v.path("chunk_id").asText()));
            for(var chunk:sorted){String id=chunk.path("chunk_id").asText();if(doc.equals(afterDoc)&&id.compareTo(afterChunk)<=0)continue;
                rows.add(chunk);lastDoc=doc;lastChunk=id;if(rows.size()==500)break outer;}
        }
        return Map.of("rows",rows,"after_doc",lastDoc,"after_chunk",lastChunk,"done",rows.size()<500);
    }
    Object submit(JsonNode body){
        if(!settings.kb)throw new ApiException(409,"kb_async_disabled");
        var document=body.path("document");String doc=PersistenceService.id(Json.required(document,"doc_id",128));
        if(doc.startsWith("bld_")||json.write(body).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>8*1024*1024)throw new ApiException(422,"invalid_async_document");
        var source=body.path("source");SpaceAccess.site(source);SpaceAccess.space(source);
        if(!doc.equals(Json.required(source,"doc_id",128))||!Json.required(source,"content_hash",64).matches("[a-f0-9]{64}"))throw new ApiException(422,"invalid_source_snapshot");
        Json.required(source,"source_version",200);
        if(!body.has("expected_seq")||body.path("expected_seq").asLong(-1)<0)throw new ApiException(422,"expected_sequence_required");
        ObjectNode input=((ObjectNode)body).deepCopy();input.remove("expected_seq");
        return jobs.tx.execute(t->{
            jobs.lock("kb:"+doc,"KB");
            String id=jobs.submit("KB","kb:"+doc,"",input,json.write(input).getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                Json.hash("kb:"+doc+":"+Json.required(body,"idempotency_key",200)),body.path("expected_seq").asLong());
            var existing=store.db.queryForList("SELECT site,space_id FROM app_document_sources WHERE doc_id=?",doc);
            if(Set.of("QUEUED","RETRY_WAIT","RUNNING").contains(AsyncJobs.s(jobs.get(id),"status")) && !existing.isEmpty()&&(!store.str(existing.getFirst(),"site").equals(source.path("site").asText())||!store.str(existing.getFirst(),"space_id").equals(source.path("space_id").asText())))
                if(store.db.update("UPDATE app_document_sources SET active=FALSE WHERE doc_id=? AND active=TRUE",doc)>0)store.db.update("UPDATE app_chat_cache_state SET catalog_version=catalog_version+1 WHERE id=1");
            return jobs.view(id);
        });
    }
    void delete(String doc){jobs.tx.executeWithoutResult(t->{jobs.cancel("kb:"+doc,"KB");store.db.update("UPDATE app_document_sources SET active=FALSE WHERE doc_id=?",doc);store.db.update("UPDATE app_kb_documents SET active=FALSE WHERE doc_id=?",doc);mapper.changed();store.db.update("UPDATE app_chat_cache_state SET catalog_version=catalog_version+1 WHERE id=1");});}
    JsonNode stage(AsyncJobs.Claim c,JsonNode result){
        String doc=c.input().path("document").path("doc_id").asText();
        for(String field:List.of("content","source_url","title","metadata"))if(!c.input().path("document").path(field).equals(result.path("document").path(field)))throw new ApiException(422,"document_input_changed");
        if(!doc.equals(result.path("document").path("doc_id").asText())||!result.path("lexical_rows").isArray()||!result.path("evidence").isArray()||!result.path("sections").isArray()
            ||result.path("evidence").isEmpty()||result.path("evidence").size()>15000||result.path("sections").size()>15000)throw new ApiException(422,"invalid_document_result");
        if(result.path("evidence").size()!=result.path("document").path("chunks").size()||result.path("lexical_rows").size()!=result.path("evidence").size())throw new ApiException(422,"invalid_document_result");
        var canonical=new HashSet<String>();for(var chunk:result.path("document").path("chunks"))if(!canonical.add(Json.required(chunk,"chunk_id",256)))throw new ApiException(422,"duplicate_build_chunk");
        for(String field:List.of("lexical_rows","evidence")){var keys=new HashSet<String>();for(var row:result.path(field))if(!doc.equals(row.path("doc_id").asText())||!keys.add(Json.required(row,"chunk_id",256)))throw new ApiException(422,"invalid_build_identity");if(!keys.equals(canonical))throw new ApiException(422,"invalid_build_identity");}
        for(String kind:List.of("evidence","sections")){
            vectors.initialize(kind,result.path("evidence").get(0).path("embedding").size());
            var rows=result.path(kind);Set<String> ids=new HashSet<>();
            for(var row:rows)if(!doc.equals(row.path("doc_id").asText())||!ids.add(Json.required(row,"chunk_id",256)))throw new ApiException(422,"invalid_build_identity");
            for(int i=0;i<rows.size();i+=128){if(!jobs.valid(c))throw new ApiException(409,"stale_worker");var batch=json.array();for(int j=i;j<Math.min(i+128,rows.size());j++)batch.add(rows.get(j));vectors.upsertBuild(kind,json.object().set("rows",batch),c.build());}
            vectors.verifyBuild(kind,c.build(),rows);
        }
        var source=c.input().path("source");String hash=Json.hash(json.write(result));
        if(!jobs.valid(c))throw new ApiException(409,"stale_worker");
        store.db.update("INSERT INTO app_kb_builds(build_id,doc_id,job_id,fence,payload,lexical_rows,manifest_hash,published,created_at,site,space_id) VALUES(?,?,?,?,?,?,?,FALSE,?,?,?)",c.build(),doc,c.id(),c.fence(),json.write(result.path("document")),json.write(result.path("lexical_rows")),hash,Json.now(),source.path("site").asText(),source.path("space_id").asText());
        return json.object().put("build_id",c.build()).put("manifest_hash",hash).put("evidence_count",result.path("evidence").size()).put("section_count",result.path("sections").size());
    }
    void publish(AsyncJobs.Claim c,JsonNode result){
        String doc=c.input().path("document").path("doc_id").asText();var previous=mapper.document(doc);
        // Archive the baseline exactly once; old readers keep their complete immutable snapshot.
        if(previous!=null && (store.str(previous,"active_build_id")==null||store.str(previous,"active_build_id").isEmpty())){
            var legacy=store.db.queryForList("SELECT payload FROM app_kb_chunks WHERE doc_id=? ORDER BY chunk_id",doc).stream().map(r->json.read(store.str(r,"payload"))).toList();
            var source=store.db.queryForList("SELECT site,space_id FROM app_document_sources WHERE doc_id=?",doc);
            store.db.update("INSERT INTO app_kb_builds(build_id,doc_id,job_id,fence,payload,lexical_rows,manifest_hash,published,created_at,site,space_id) VALUES(?,?,NULL,0,?,?,?,TRUE,?,?,?)",doc,doc,store.str(previous,"payload"),json.write(legacy),store.str(previous,"content_hash"),Json.now(),source.isEmpty()?"":store.str(source.getFirst(),"site"),source.isEmpty()?"":store.str(source.getFirst(),"space_id"));
        }
        ObjectNode save=json.object().set("document",result.path("document"));save.set("lexical_rows",result.path("lexical_rows"));save.put("expected_revision",previous==null?-1:((Number)previous.get("revision")).longValue());
        data.save(save);
        var source=c.input().path("source");String token="job:"+c.id();
        catalog.stage(doc,SpaceAccess.site(source),SpaceAccess.space(source),source.path("source_version").asText(),source.path("content_hash").asText(),token,Json.now());
        var document=result.path("document");
        store.db.update("UPDATE app_document_sources SET active=TRUE,title=?,source_url=?,space_label=?,doc_type=?,last_updated=? WHERE doc_id=? AND sync_token=?",Json.text(document,"title",doc),Json.text(document,"source_url",""),Json.text(document,"space",""),Json.text(document,"doc_type",""),Json.text(document,"last_updated",""),doc,token);
        store.db.update("UPDATE app_kb_documents SET active=TRUE,active_build_id=? WHERE doc_id=?",c.build(),doc);mapper.changed();
        store.db.update("UPDATE app_kb_builds SET published=TRUE WHERE build_id=? AND job_id=? AND fence=?",c.build(),c.id(),c.fence());
        store.db.update("UPDATE app_chat_cache_state SET catalog_version=catalog_version+1 WHERE id=1");
    }
}
