package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class AttachmentController {
    private final AttachmentService files; private final Store store; private final Json json; private final PythonClient python;
    AttachmentController(AttachmentService files,Store store,Json json,PythonClient python){this.files=files;this.store=store;this.json=json;this.python=python;}
    @GetMapping("/api/attachments/status") Object status(){return Map.of("enabled",true);}
    @PostMapping("/api/attachment-batches") Object batch(Principal actor,@RequestBody JsonNode body){return files.batch(actor.getName(),body);}
    @GetMapping("/api/attachment-batches/{id}") Object batch(Principal actor,@PathVariable String id){
        var row=store.one("SELECT * FROM app_batches WHERE id=? AND owner_id=?",id,actor.getName());
        if(((Number)row.get("expires_at")).longValue()<=java.time.Instant.now().getEpochSecond())throw new ApiException(410,"batch_expired");
        return Map.of("id",id,"attachments",store.db.queryForList("SELECT * FROM app_attachments WHERE batch_id=? AND deleted=FALSE",id).stream().map(files::view).toList());
    }
    @PostMapping("/api/attachment-batches/{id}/files") Object upload(Principal actor,@PathVariable String id,HttpServletRequest request)throws java.io.IOException {
        String header=request.getHeader("X-File-Name-B64"),filename;
        try{filename=new String(Base64.getUrlDecoder().decode(header),StandardCharsets.UTF_8);}catch(Exception error){throw new ApiException(422,"invalid_filename");}
        if(request.getContentLengthLong()>50*1024*1024)throw new ApiException(413,"file_too_large");
        byte[] raw=request.getInputStream().readNBytes(50*1024*1024+1);
        var accepted=files.upload(actor.getName(),id,filename,Optional.ofNullable(request.getContentType()).orElse("application/octet-stream"),raw);
        return ResponseEntity.ok(accepted);
    }
    @GetMapping("/api/attachments/{id}") Object get(Principal actor,@PathVariable String id){return files.view(files.owned(actor.getName(),id));}
    @GetMapping("/api/attachments/{id}/evidence") Object evidence(Principal actor,@PathVariable String id){return Map.of("items",json.read(store.str(files.owned(actor.getName(),id),"evidence")));}
    @DeleteMapping("/api/attachments/{id}") Object delete(Principal actor,@PathVariable String id){files.remove(actor.getName(),id);return Map.of("deleted",true);}
    @PostMapping("/api/attachments/{id}/retry") Object retry(Principal actor,@PathVariable String id){files.retry(actor.getName(),id);return files.view(files.owned(actor.getName(),id));}
    @GetMapping("/api/attachments/{id}/content") ResponseEntity<byte[]> content(Principal actor,@PathVariable String id,
        @RequestParam(value="expected_hash",required=false) String hash,@RequestParam(value="expected_version",required=false) Integer version){
        var row=files.owned(actor.getName(),id);
        if(hash!=null && !hash.equals(store.str(row,"sha256")) || version!=null && version!=store.number(row,"evidence_version"))throw new ApiException(409,"source_evidence_changed");
        return contentResponse(row);
    }
    @GetMapping("/api/attachments/{id}/preview") ResponseEntity<byte[]> preview(Principal actor,@PathVariable String id,@RequestParam(defaultValue="1") int page){
        if(page<1 || page>300)throw new ApiException(422,"invalid_page");
        var row=files.owned(actor.getName(),id);byte[] bytes=python.preview(id,store.str(row,"filename"),store.str(row,"mime_type"),files.content(row),page);
        files.owned(actor.getName(),id);return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).header("Cache-Control","no-store").body(bytes);
    }
    ResponseEntity<byte[]> contentResponse(Map<String,Object> row){
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(store.str(row,"mime_type")))
            .header("X-Content-Type-Options","nosniff")
            .header("Content-Disposition",ContentDisposition.attachment().filename(store.str(row,"filename"),StandardCharsets.UTF_8).build().toString())
            .header("Cache-Control","no-store").body(files.content(row));
    }
    @PatchMapping("/api/attachments/{id}/evidence/{evidence}") Object correct(Principal actor,@PathVariable String id,@PathVariable String evidence,@RequestBody JsonNode body){return files.correct(actor.getName(),id,evidence,body);}
    @GetMapping("/api/attachments/{id}/evidence/{evidence}/revisions") Object revisions(Principal actor,@PathVariable String id,@PathVariable String evidence){
        files.owned(actor.getName(),id);return Map.of("items",store.db.queryForList("SELECT * FROM app_revisions WHERE attachment_id=? AND evidence_id=? ORDER BY created_at",id,evidence));
    }
}
