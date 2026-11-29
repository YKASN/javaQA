package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.*;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AttachmentService {
    final Store store; final Json json; final PythonClient python; final BackendProperties properties;final PersistenceMapper blobs;
    // Direct parser calls have no queue; slow tools cannot accumulate unbounded local work.
    final Semaphore parsers=new Semaphore(2);
    final org.springframework.transaction.support.TransactionTemplate tx;
    AttachmentService(Store store,Json json,PythonClient python,BackendProperties properties,PersistenceMapper blobs,org.springframework.transaction.PlatformTransactionManager manager){this.store=store;this.json=json;this.python=python;this.properties=properties;this.blobs=blobs;this.tx=new org.springframework.transaction.support.TransactionTemplate(manager);}
    @org.springframework.scheduling.annotation.Scheduled(initialDelay=60000,fixedDelay=60000)
    void expire() {
        long now=Instant.now().getEpochSecond();
        store.db.update("UPDATE app_attachments SET deleted=TRUE,status='deleted',evidence_version=evidence_version+1 WHERE deleted=FALSE AND expires_at<=?",now);
        store.db.update("DELETE FROM app_attachment_blobs WHERE attachment_id IN (SELECT id FROM app_attachments WHERE deleted=TRUE)");
    }
    Map<String,Object> owned(String actor,String id) {
        store.user(actor);
        var row=store.one("SELECT * FROM app_attachments WHERE id=? AND owner_id=? AND deleted=FALSE",id,actor);
        if(((Number)row.get("expires_at")).longValue()<=Instant.now().getEpochSecond())throw new ApiException(404,"attachment_expired");
        if(!List.of("draft","chat").contains(store.str(row,"scope")))throw new ApiException(404,"attachment_not_found");
        return row;
    }
    Map<String,Object> authorized(String actor,String chat,String id) {
        var row=owned(actor,id);
        if(!"chat".equals(store.str(row,"scope")) || !Objects.equals(chat,store.str(row,"chat_id")))throw new ApiException(404,"attachment_not_found");
        store.owned(actor,chat);
        if(!List.of("ready","needs_review").contains(store.str(row,"status")))throw new ApiException(409,"attachment_not_ready");
        return row;
    }
    ObjectNode view(Map<String,Object> row) {
        String filename=store.str(row,"filename");int dot=filename.lastIndexOf('.');
        return json.object().put("id",store.str(row,"id")).put("owner_id",store.str(row,"owner_id"))
            .put("scope",store.str(row,"scope")).put("chat_id",store.str(row,"chat_id"))
            .put("filename",filename).put("extension",dot>=0?filename.substring(dot).toLowerCase(Locale.ROOT):"")
            .put("mime_type",store.str(row,"mime_type")).put("size_bytes",((Number)row.get("size_bytes")).longValue())
            .put("sha256",store.str(row,"sha256")).put("status",store.str(row,"status"))
            .put("evidence_version",store.number(row,"evidence_version")).put("error_code",store.str(row,"error_code"))
            .put("expires_at",((Number)row.get("expires_at")).longValue())
            .put("status_url","/api/attachments/"+store.str(row,"id"));
    }
    @Transactional
    ObjectNode batch(String actor,JsonNode body) {
        String scope=Json.text(body,"scope","draft"),chat=Json.text(body,"chat_id",null);
        if(!List.of("draft","chat").contains(scope) || body.hasNonNull("topic_id") || (scope.equals("draft") && chat!=null) || (scope.equals("chat") && chat==null))
            throw new ApiException(422,"invalid_batch_scope");
        if(chat!=null)store.owned(actor,chat);
        String id="atb_"+Json.id().replace("-","");
        store.db.update("INSERT INTO app_batches(id,owner_id,scope,chat_id,expires_at) VALUES(?,?,?,?,?)",id,actor,scope,chat,Instant.now().getEpochSecond()+86400);
        return json.object().put("id",id);
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    ObjectNode upload(String actor,String batchId,String filename,String mime,byte[] raw) {
        if(raw.length==0 || raw.length>50*1024*1024 || filename.isBlank() || filename.length()>255 || filename.contains("/") || filename.contains("\\") || filename.contains("\u0000"))
            throw new ApiException(422,"invalid_upload");
        key();
        if(!parsers.tryAcquire())throw new ApiException(429,"parser_capacity_exhausted");
        try {
            String id=tx.execute(t->{
                store.user(actor);
                var batch=store.one("SELECT * FROM app_batches WHERE id=? AND owner_id=? FOR UPDATE",batchId,actor);
                if(((Number)batch.get("expires_at")).longValue()<=Instant.now().getEpochSecond())throw new ApiException(410,"batch_expired");
                if(store.number(batch,"file_count")>=10 || ((Number)batch.get("total_bytes")).longValue()+raw.length>100*1024*1024)throw new ApiException(413,"batch_limit_exceeded");
                if(batch.get("chat_id")!=null)store.owned(actor,store.str(batch,"chat_id"));
                String next="att_"+Json.id().replace("-",""),hash=Json.hash(raw);
                store.db.update("INSERT INTO app_attachments(id,batch_id,owner_id,scope,chat_id,filename,mime_type,size_bytes,sha256,status,evidence_version,evidence,expires_at) VALUES(?,?,?,?,?,?,?,?,?,'parsing',1,'[]',?)",
                    next,batchId,actor,store.str(batch,"scope"),store.str(batch,"chat_id"),filename,mime,raw.length,hash,batch.get("expires_at"));
                write(next,actor,hash,raw);
                store.db.update("UPDATE app_batches SET file_count=file_count+1,total_bytes=total_bytes+? WHERE id=?",raw.length,batchId);
                return next;
            });
            parse(id,actor,1);
            return view(owned(actor,id));
        }finally{parsers.release();}
    }
    void parse(String id,String actor,int version) {
        try {
            var snapshot=owned(actor,id);
            if(store.number(snapshot,"evidence_version")!=version || !"parsing".equals(store.str(snapshot,"status")))return;
            // No SQL transaction spans the tool HTTP request.
            JsonNode parsed=python.parse(id,store.str(snapshot,"filename"),store.str(snapshot,"mime_type"),content(snapshot));
            tx.executeWithoutResult(t->{
                // Recheck enabled identity and attachment state in the short publication transaction.
                store.db.queryForList("SELECT id FROM app_users WHERE id=? FOR UPDATE",actor);
                store.db.queryForList("SELECT id FROM app_attachments WHERE id=? FOR UPDATE",id);
                var current=owned(actor,id);
                if(store.number(current,"evidence_version")!=version || !"parsing".equals(store.str(current,"status"))
                    || !Objects.equals(current.get("sha256"),snapshot.get("sha256"))
                    || !Objects.equals(current.get("scope"),snapshot.get("scope"))
                    || !Objects.equals(current.get("chat_id"),snapshot.get("chat_id")))return;
                if(current.get("chat_id")!=null)store.owned(actor,store.str(current,"chat_id"));
                var projection=parsedEvidence(current,version,parsed);
                store.db.update("UPDATE app_attachments SET evidence=?,status=?,error_code='' WHERE id=? AND deleted=FALSE AND evidence_version=? AND status='parsing' AND expires_at>? AND owner_id=? AND sha256=?",
                    projection.path("evidence").toString(),projection.path("status").asText(),id,version,Instant.now().getEpochSecond(),actor,store.str(snapshot,"sha256"));
            });
        }catch(Exception error){store.db.update("UPDATE app_attachments SET status='failed',error_code='parse_failed' WHERE id=? AND owner_id=? AND deleted=FALSE AND status='parsing' AND evidence_version=?",id,actor,version);}
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void retry(String actor,String id) {
        if(!parsers.tryAcquire())throw new ApiException(429,"parser_capacity_exhausted");
        try {
            int version=tx.execute(t->{
                store.db.queryForList("SELECT id FROM app_attachments WHERE id=? FOR UPDATE",id);
                var row=owned(actor,id);int next=store.number(row,"evidence_version")+1;
                store.db.update("UPDATE app_attachments SET status='parsing',evidence_version=?,error_code='',parse_job_id=NULL WHERE id=?",next,id);
                return next;
            });
            parse(id,actor,version);
        }finally{parsers.release();}
    }
    @Transactional
    void remove(String actor,String id) {
        store.db.queryForList("SELECT id FROM app_attachments WHERE id=? FOR UPDATE",id);
        owned(actor,id);store.db.update("UPDATE app_attachments SET deleted=TRUE,status='deleted',evidence_version=evidence_version+1 WHERE id=?",id);
        blobs.blobDelete(id);
    }
    @Transactional
    ObjectNode correct(String actor,String id,String evidenceId,JsonNode body) {
        store.db.queryForList("SELECT id FROM app_attachments WHERE id=? FOR UPDATE",id);
        var row=owned(actor,id);int version=store.number(row,"evidence_version");
        if(body.path("expected_version").asInt(-1)!=version)throw new ApiException(409,"evidence_version_changed");
        String text=Json.required(body,"corrected_content",200000),reason=Json.text(body,"reason","");
        if(reason.length()>500)throw new ApiException(422,"reason_too_long");
        ArrayNode items=(ArrayNode)json.read(store.str(row,"evidence"));boolean found=false;
        for(JsonNode value:items) {
            ObjectNode item=(ObjectNode)value;
            if(evidenceId.equals(item.path("evidence_id").asText())) {
                String previous=item.path("content").asText();
                store.db.update("INSERT INTO app_revisions(id,attachment_id,evidence_id,from_version,to_version,previous_content,corrected_content,reason,created_at) VALUES(?,?,?,?,?,?,?,?,?)",
                    Json.id(),id,evidenceId,version,version+1,previous,text,reason,Json.now());
                if(!item.has("original_content"))item.put("original_content",previous);
                item.put("content",text);found=true;
            }
            item.put("version",version+1).put("source_version",version+1).put("content_hash",Json.hash(item.path("content").asText()));
            item.put("evidence_ref","ev_"+Json.hash(id+":"+item.path("evidence_id").asText()+":"+(version+1)+":"+item.path("content_hash").asText()).substring(0,32));
        }
        if(!found)throw new ApiException(404,"evidence_not_found");
        boolean review=false;
        for(JsonNode item:items)if(item.hasNonNull("confidence") && item.path("confidence").asDouble()<0.8 && !item.has("original_content"))review=true;
        if(store.db.update("UPDATE app_attachments SET evidence=?,evidence_version=evidence_version+1,status=? WHERE id=? AND evidence_version=? AND deleted=FALSE",json.write(items),review?"needs_review":"ready",id,version)!=1)
            throw new ApiException(409,"evidence_version_changed");
        return view(owned(actor,id));
    }
    ObjectNode parsedEvidence(Map<String,Object> row,int version,JsonNode parsed){
        String id=store.str(row,"id");
            ArrayNode items=json.array();boolean review=false;
            if(!parsed.path("items").isArray())throw new ApiException(502,"parser_contract_invalid");
            for(JsonNode value:parsed.path("items")) {
                ObjectNode item=value.deepCopy();String text=Json.text(item,"content","");
                item.put("attachment_id",id).put("version",version).put("source_version",version)
                    .put("filename",store.str(row,"filename")).put("content_hash",Json.hash(text))
                    .put("evidence_ref","ev_"+Json.hash(id+":"+Json.text(item,"evidence_id","")+":"+version+":"+Json.hash(text)).substring(0,32));
                if(!item.path("confidence").isNull() && item.has("confidence") && item.path("confidence").asDouble()<0.8)review=true;
                items.add(item);
            }
        ObjectNode projection=json.object();projection.set("evidence",items);projection.put("status",review||items.isEmpty()?"needs_review":"ready");return projection;
    }
    byte[] content(Map<String,Object> row) {
        try {
            var blob=blobs.blob(store.str(row,"id"));
            if(blob==null)throw new ApiException(503,"attachment_content_unavailable");
            byte[] sealed=(byte[])blob.get("content");
            if(!Json.hash(sealed).equals(blob.get("content_hash")))throw new ApiException(503,"attachment_content_unavailable");
            if(sealed.length<28)throw new IllegalArgumentException();
            byte[] nonce=Arrays.copyOfRange(sealed,0,12);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(aad(store.str(row,"id"),store.str(row,"owner_id"),store.str(row,"sha256")));
            byte[] raw=cipher.doFinal(Arrays.copyOfRange(sealed,12,sealed.length));
            if(!Json.hash(raw).equals(store.str(row,"sha256")))throw new IllegalArgumentException();
            return raw;
        }catch(ApiException error){throw error;}catch(Exception error){throw new ApiException(503,"attachment_content_unavailable");}
    }
    private void write(String id,String actor,String hash,byte[] raw) {
        try {
            byte[] nonce=new byte[12];new SecureRandom().nextBytes(nonce);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(),new GCMParameterSpec(128,nonce));cipher.updateAAD(aad(id,actor,hash));
            byte[] sealed=cipher.doFinal(raw);
            byte[] encrypted=ByteBuffer.allocate(nonce.length+sealed.length).put(nonce).put(sealed).array();
            blobs.blobInsert(id,encrypted,Json.hash(encrypted));
        }catch(ApiException error){throw error;}catch(Exception error){throw new ApiException(503,"attachment_storage_unavailable");}
    }
    private SecretKeySpec key(){try {byte[] value=Base64.getUrlDecoder().decode(properties.attachmentKey());if(value.length!=32)throw new IllegalArgumentException();return new SecretKeySpec(value,"AES");}
        catch(Exception error){throw new ApiException(503,"attachment_key_not_configured");}}
    private byte[] aad(String id,String actor,String hash){return (id+":"+actor+":"+hash).getBytes(java.nio.charset.StandardCharsets.UTF_8);}
}
