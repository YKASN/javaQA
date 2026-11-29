package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;

/** Business authorization for saved evidence; no Python or enterprise body reads. */
@Service
class EvidenceAuthorization {
    private final Store store;
    private final Json json;
    private final SpaceAccess spaces;
    private final AttachmentService files;

    EvidenceAuthorization(Store store,Json json,SpaceAccess spaces,AttachmentService files) {
        this.store=store;this.json=json;this.spaces=spaces;this.files=files;
    }

    private void checkProvenance(JsonNode provenance) {
        if(!"evidence.provenance.v1".equals(provenance.path("schema_version").asText())
            || !provenance.path("complete").isBoolean() || !provenance.path("complete").booleanValue())
            throw new ApiException(409,"source_provenance_incomplete");
    }

    void verifyProvenance(String actor,String chat,JsonNode provenance) {
        checkProvenance(provenance);verify(actor,chat,provenance.path("dependencies"));
    }

    void verify(String actor,String chat,JsonNode dependencies) {
        ContextTrace.measure("evidence_owner",()->store.owned(actor,chat)); // Also checks the currently enabled identity, even for an empty list.
        verifyDependencies(actor,chat,dependencies);
    }

    private void verifyDependencies(String actor,String chat,JsonNode dependencies) {
        if(!dependencies.isArray() || dependencies.size()>500)
            throw new ApiException(409,"source_provenance_incomplete");
        var knowledge=new LinkedHashSet<String>();
        for(JsonNode dependency:dependencies) {
            if(!dependency.isObject())throw new ApiException(409,"source_provenance_incomplete");
            String id=Json.required(dependency,"doc_id",200);
            String type=Json.text(dependency,"source_type","knowledge");
            String kind=Json.text(dependency,"content_kind","excerpt");
            if((dependency.has("source_type") && !dependency.path("source_type").isTextual())
                || (dependency.has("content_kind") && !dependency.path("content_kind").isTextual())
                || !List.of("excerpt","file").contains(kind))
                throw new ApiException(409,"source_provenance_incomplete");
            switch(type) {
                case "knowledge" -> knowledge.add(id);
                case "attachment" -> { }
                case "personal" -> throw new ApiException(410,"personal_library_removed");
                default -> throw new ApiException(409,"source_provenance_incomplete");
            }
        }
        if(!knowledge.isEmpty()) {
            var body=json.object();body.set("doc_ids",json.node(knowledge));
            var allowed=spaces.access(actor,body).get("allowed_doc_ids");
            if(!(allowed instanceof List<?> ids) || !knowledge.equals(new HashSet<>(ids)))
                throw new ApiException(404,"source_not_found");
        }
        // Reuse attachment records only inside this boundary, never across model/release checks.
        var attachments=new HashMap<String,Map<String,Object>>();
        for(JsonNode dependency:dependencies) {
            if(!"attachment".equals(Json.text(dependency,"source_type","knowledge")))continue;
            String id=dependency.path("doc_id").asText();
            if(id.startsWith("attachment:"))id=id.substring("attachment:".length());
            var row=attachments.computeIfAbsent(id,key->files.authorized(actor,chat,key));
            JsonNode version=dependency.path("version");
            String hash=Json.text(dependency,"content_hash","");
            if((!version.isTextual() && !version.isIntegralNumber()) || hash.isBlank())
                throw new ApiException(403,"source_provenance_unavailable");
            if(!Integer.toString(store.number(row,"evidence_version")).equals(version.asText()))
                throw new ApiException(409,"document_version_changed");
            if("file".equals(Json.text(dependency,"content_kind","excerpt"))) {
                if(!hash.equals(store.str(row,"sha256")))throw new ApiException(409,"document_version_changed");
            }else {
                JsonNode items=json.read(store.str(row,"evidence"));
                if(!items.isArray())throw new ApiException(409,"source_provenance_incomplete");
                boolean found=false;
                for(JsonNode item:items)if(hash.equals(item.path("content_hash").asText())){found=true;break;}
                if(!found)throw new ApiException(409,"document_version_changed");
            }
        }
    }
}
