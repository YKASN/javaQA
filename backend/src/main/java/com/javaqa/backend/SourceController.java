package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.security.Principal;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
class SourceController {
    @org.springframework.beans.factory.annotation.Autowired private KnowledgeDirectory directory;
    private final Store store;private final Json json;private final PythonClient python;private final ChatService chats;private final AttachmentService files;private final SpaceAccess spaces;
    SourceController(Store store,Json json,PythonClient python,ChatService chats,AttachmentService files,SpaceAccess spaces){this.store=store;this.json=json;this.python=python;this.chats=chats;this.files=files;this.spaces=spaces;}
    @GetMapping("/api/documents") Object documents(Principal actor){return directory.documents(actor.getName());}
    @GetMapping("/api/metrics") Object metrics(Principal actor){
        if(!"admin".equals(store.str(store.user(actor.getName()),"role")))throw new ApiException(403,"administrator_required");
        var docs=directory.documents(actor.getName());
        return Map.of("indexedDocs",docs,"counts",Map.of("documents",docs.size()));
    }
    @GetMapping("/api/documents/{id}") Object document(Principal actor,@PathVariable String id){return python.json("GET","/api/access/documents/"+PythonClient.segment(id)+"/source",actor.getName(),null);}
    @GetMapping("/api/messages/{id}/evidence/{reference}") Object evidence(Principal actor,@PathVariable String id,@PathVariable String reference){
        var message=store.messageRow(id);String chat=store.str(message,"chat_id");store.owned(actor.getName(),chat);
        JsonNode parts=json.read(store.str(message,"parts"));chats.verifyParts(actor.getName(),chat,parts);
        JsonNode evidence=null;
        for(JsonNode part:parts)if("tool-rag_search".equals(part.path("type").asText()))for(JsonNode citation:part.path("output"))
            if(reference.equals(citation.path("evidence_ref").asText()))evidence=citation;
        if(evidence==null)throw new ApiException(404,"evidence_not_found");
        JsonNode source;String type=evidence.path("source_type").asText("knowledge");
        if(type.equals("knowledge")){
            // Display the saved excerpt with its original metadata, not a relabelled current body.
            ObjectNode saved=evidence.deepCopy();
            saved.put("content",evidence.path("snippet").asText(evidence.path("chunk_text").asText()))
                .put("read_status","saved_evidence_excerpt");
            source=saved;
        }else if(type.equals("attachment")){
            String attachment=evidence.path("attachment_id").asText(evidence.path("doc_id").asText());
            if(attachment.startsWith("attachment:"))attachment=attachment.substring("attachment:".length());
            var row=files.authorized(actor.getName(),chat,attachment);
            String version=evidence.hasNonNull("source_version")?evidence.path("source_version").asText():evidence.path("version").asText();
            if(!Integer.toString(store.number(row,"evidence_version")).equals(version))throw new ApiException(409,"source_evidence_changed");
            if("file".equals(evidence.path("content_kind").asText())){
                if(!store.str(row,"sha256").equals(evidence.path("content_hash").asText()))throw new ApiException(409,"source_evidence_changed");
                source=json.object().put("read_status","original_file").put("content",evidence.path("snippet").asText())
                    .put("image_url","/api/attachments/"+attachment+"/content?expected_hash="+store.str(row,"sha256")+"&expected_version="+store.number(row,"evidence_version"));
            }else{
                source=null;
                for(JsonNode item:json.read(store.str(row,"evidence")))if(item.path("evidence_id").asText().equals(evidence.path("evidence_id").asText())
                    && item.path("content_hash").asText().equals(evidence.path("content_hash").asText()))source=item;
                if(source==null)throw new ApiException(409,"source_evidence_changed");
            }
        }else throw new ApiException(410,"source_type_removed");
        return Map.of("evidence",evidence,"source",source);
    }
}
