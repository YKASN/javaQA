package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EvidenceAuthorizationTest {
    final Json json=new Json(new ObjectMapper());
    final Store store=mock(Store.class,CALLS_REAL_METHODS);
    final SpaceAccess spaces=mock(SpaceAccess.class);
    final AttachmentService files=mock(AttachmentService.class);
    final EvidenceAuthorization authorization=new EvidenceAuthorization(store,json,spaces,files);

    @BeforeEach void setup() {
        doReturn(Map.of()).when(store).owned("alice","chat");
    }
    ArrayNode knowledge() {
        return json.array().add(json.object().put("doc_id","doc1").put("source_type","knowledge")
            .put("version","old-version").put("content_hash","old-hash"));
    }
    ArrayNode attachment(String kind,String hash,int version) {
        return json.array().add(json.object().put("doc_id","attachment:att_test").put("source_type","attachment")
            .put("content_kind",kind).put("content_hash",hash).put("version",version));
    }
    void readyAttachment() {
        when(files.authorized("alice","chat","att_test")).thenReturn(Map.of(
            "evidence_version",2,"sha256","file-hash","evidence","[{\"content_hash\":\"excerpt-hash\"}]"));
    }
    @Test void enterpriseVersionsDoNotGrantOrDenyAndDuplicateDocumentsAreBatched() {
        when(spaces.access(eq("alice"),any())).thenReturn(Map.of("allowed_doc_ids",List.of("doc1")));
        var dependencies=knowledge();dependencies.add(dependencies.get(0).deepCopy());
        authorization.verify("alice","chat",dependencies);
        verify(spaces).access(eq("alice"),argThat(body->body.path("doc_ids").size()==1));
        verifyNoInteractions(files);
    }
    @Test void revokedUnknownAndInactiveDocumentsAreDenied() {
        when(spaces.access(eq("alice"),any())).thenReturn(Map.of("allowed_doc_ids",List.of()));
        assertThatThrownBy(()->authorization.verify("alice","chat",knowledge()))
            .isInstanceOf(ApiException.class).hasMessage("source_not_found");
    }
    @Test void emptyDependenciesStillCheckCurrentIdentityAndChatOwnership() {
        doThrow(new ApiException(403,"actor_disabled")).when(store).owned("alice","chat");
        assertThatThrownBy(()->authorization.verify("alice","chat",json.array())).hasMessage("actor_disabled");
        verifyNoInteractions(spaces,files);
    }
    @Test void malformedAndRetiredLineageNeverBecomesReusable() {
        assertThatThrownBy(()->authorization.verify("alice","chat",json.object())).hasMessage("source_provenance_incomplete");
        var retired=json.array().add(json.object().put("doc_id","retired").put("source_type","personal"));
        assertThatThrownBy(()->authorization.verify("alice","chat",retired)).hasMessage("personal_library_removed");
        var unknown=json.array().add(json.object().put("doc_id","x").put("source_type","unknown"));
        assertThatThrownBy(()->authorization.verify("alice","chat",unknown)).hasMessage("source_provenance_incomplete");
        var incomplete=json.object().put("complete",true);incomplete.set("dependencies",json.array());
        assertThatThrownBy(()->authorization.verifyProvenance("alice","chat",incomplete)).hasMessage("source_provenance_incomplete");
    }
    @Test void attachmentsRequireCurrentVersionAndMatchingExcerptOrFileHash() {
        readyAttachment();
        authorization.verify("alice","chat",attachment("excerpt","excerpt-hash",2));
        authorization.verify("alice","chat",attachment("file","file-hash",2));
        assertThatThrownBy(()->authorization.verify("alice","chat",attachment("excerpt","excerpt-hash",1))).hasMessage("document_version_changed");
        assertThatThrownBy(()->authorization.verify("alice","chat",attachment("excerpt","other",2))).hasMessage("document_version_changed");
        assertThatThrownBy(()->authorization.verify("alice","chat",attachment("file","other",2))).hasMessage("document_version_changed");
        var missing=attachment("file","file-hash",2);((com.fasterxml.jackson.databind.node.ObjectNode)missing.get(0)).remove("version");
        assertThatThrownBy(()->authorization.verify("alice","chat",missing)).hasMessage("source_provenance_unavailable");
    }
    @Test void attachmentOwnerScopeExpiryAndReviewStateFailuresPropagate() {
        for(String code:List.of("attachment_not_found","attachment_expired","attachment_not_ready")) {
            doThrow(new ApiException(404,code)).when(files).authorized("alice","chat","att_test");
            assertThatThrownBy(()->authorization.verify("alice","chat",attachment("file","file-hash",2))).hasMessage(code);
        }
    }
}
