package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:persistence-test;DB_CLOSE_DELAY=-1",
    "javaqa.internal-token=persistence-internal-0123456789abcdef0123456789",
    "javaqa.catalog-token=persistence-publisher-0123456789abcdef0123456789",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s="})
@AutoConfigureMockMvc
class PersistenceIntegrationTest {
    static final String INTERNAL="persistence-internal-0123456789abcdef0123456789",PUBLISHER="persistence-publisher-0123456789abcdef0123456789";
    @Autowired MockMvc mvc;@Autowired Store store;@Autowired Json json;@Autowired SpaceAccess spaces;
    @Autowired AttachmentService attachments;@Autowired PersistenceMapper persistence;
    @Autowired PersistenceService sharedData;
    @BeforeEach void reset(){
        store.db.update("DELETE FROM app_persistence_objects WHERE namespace='configuration' AND object_key='department-access'");
        store.db.update("DELETE FROM app_kb_chunks");store.db.update("DELETE FROM app_kb_documents");
        store.db.update("DELETE FROM app_attachment_blobs WHERE attachment_id IN (SELECT id FROM app_attachments WHERE owner_id='storage-alice')");
        store.db.update("DELETE FROM app_attachments WHERE owner_id='storage-alice'");store.db.update("DELETE FROM app_batches WHERE owner_id='storage-alice'");
        for(String actor:List.of("storage-alice","storage-bob","storage-disabled")){
            store.db.update("DELETE FROM app_space_grants WHERE user_id=?",actor);store.db.update("DELETE FROM app_users WHERE id=?",actor);
            store.db.update("INSERT INTO app_users(id,username,name,email,disabled) VALUES(?,?,?,?,?)",actor,actor,actor,actor+"@example.invalid",actor.endsWith("disabled"));
        }
        store.db.update("DELETE FROM app_document_sources WHERE doc_id='storage-doc'");
        store.db.update("INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES('storage-doc','example.atlassian.net','1867781',TRUE,'1',?,'fixture',0)","a".repeat(64));
        store.db.update("INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES('storage-alice','example.atlassian.net','1867781',TRUE,0)");spaces.permissionsChanged();
    }
    JsonNode fixture(){return json.read("""
        {"document":{"doc_id":"storage-doc","title":"Storage contract","content":"Original Ω text","content_blocks":[{"type":"paragraph","text":"Original Ω text"}],"sections":[{"id":"section-1","navigation_text":"Storage"}],"chunks":[{"chunk_id":"chunk-1","text":"Original Ω text","index":0}]},"expected_revision":-1,"lexical_rows":[{"doc_id":"storage-doc","chunk_id":"chunk-1","chunk_index":0,"text":"Original Ω text","index_text":"original storage text","source_version":"1","content_hash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}]}
        """);}
    org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder save(JsonNode body){return post("/internal/persistence/documents").header("X-Backend-Internal-Token",INTERNAL).header("X-Catalog-Token",PUBLISHER).contentType("application/json").content(json.write(body));}
    @Test void fullDocumentRoundTripAndScopedLexical()throws Exception{
        mvc.perform(save(fixture())).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        mvc.perform(get("/internal/python/data/documents/storage-doc").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-alice"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.document.content").value("Original Ω text")).andExpect(jsonPath("$.document.sections[0].id").value("section-1"));
        mvc.perform(get("/internal/python/data/lexical").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-alice"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].chunk_id").value("chunk-1"));
        mvc.perform(get("/internal/python/data/lexical").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-bob"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty()).andExpect(jsonPath("$.after_doc").value("")).andExpect(jsonPath("$.after_chunk").value(""));
    }
    @Test void publisherAndLiveIdentityAreRequired()throws Exception{
        mvc.perform(save(fixture()).header("X-Catalog-Token","wrong")).andExpect(status().isForbidden());
        mvc.perform(save(fixture())).andExpect(status().isOk());
        mvc.perform(get("/internal/python/data/documents/storage-doc").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-bob")).andExpect(status().isNotFound());
        mvc.perform(get("/internal/python/data/revision").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-disabled")).andExpect(status().isForbidden());
        mvc.perform(get("/internal/python/data/revision").header("X-Backend-Internal-Token",INTERNAL).header("X-Backend-Execution-ID","expired").header("X-Backend-Execution-Token","invalid").param("user_id","storage-alice")).andExpect(status().isConflict());
    }
    @Test void sharedLexicalIsTrustedComputeOnlyAndRevisionBound()throws Exception{
        mvc.perform(save(fixture())).andExpect(status().isOk());
        long revision=persistence.revision();
        mvc.perform(get("/internal/python/data/lexical/shared").param("user_id","storage-alice").param("revision",""+revision))
            .andExpect(status().isForbidden());
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-disabled").param("revision",""+revision))
            .andExpect(status().isForbidden());
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL)
            .header("X-Backend-Execution-ID","expired").header("X-Backend-Execution-Token","invalid").param("user_id","storage-alice").param("revision",""+revision))
            .andExpect(status().isConflict());
        // A service-only bootstrap is corpus-wide, independent of the employee's grants. It is never returned as search output.
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-bob").param("revision",""+revision))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].doc_id").value("storage-doc"))
            .andExpect(jsonPath("$.rows[0]._lexical_build_id").value("storage-doc"));
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-alice").param("revision",""+(revision-1)))
            .andExpect(status().isConflict());
        store.db.update("UPDATE app_kb_documents SET active=FALSE WHERE doc_id='storage-doc'");persistence.changed();
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-alice").param("revision",""+persistence.revision()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty());
    }
    @Test void sharedLexicalPagesAreBoundedAndRejectPublicationBetweenPages()throws Exception{
        mvc.perform(save(fixture())).andExpect(status().isOk());
        for(int i=0;i<501;i++){
            String id=String.format("page-%04d",i);
            persistence.chunk("storage-doc",id,i,json.write(json.object().put("doc_id","storage-doc").put("chunk_id",id).put("text","storage")),"storage");
        }
        persistence.changed();long revision=persistence.revision();
        JsonNode first=json.node(sharedData.sharedLexical(revision,"",""));
        assertThat(first.path("rows").size()).isEqualTo(500);assertThat(first.path("done").asBoolean()).isFalse();
        JsonNode second=json.node(sharedData.sharedLexical(revision,first.path("after_doc").asText(),first.path("after_chunk").asText()));
        assertThat(second.path("rows").size()).isEqualTo(2);assertThat(second.path("done").asBoolean()).isTrue();
        store.db.update("UPDATE app_kb_documents SET active_build_id='bld_shared' WHERE doc_id='storage-doc'");persistence.changed();
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-alice")
            .param("revision",""+revision).param("after_doc",first.path("after_doc").asText()).param("after_chunk",first.path("after_chunk").asText()))
            .andExpect(status().isConflict());
        mvc.perform(get("/internal/python/data/lexical/shared").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-alice").param("revision",""+persistence.revision()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0]._lexical_build_id").value("bld_shared"));
    }
    @Test void repeatedImportsDoNotDuplicateAndStaleWritesFail()throws Exception{
        var body=fixture();mvc.perform(save(body)).andExpect(status().isOk());mvc.perform(save(body)).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        ((com.fasterxml.jackson.databind.node.ObjectNode)body.path("document")).put("content","changed");
        mvc.perform(save(body)).andExpect(status().isConflict());
        ((com.fasterxml.jackson.databind.node.ObjectNode)body).put("expected_revision",1);
        mvc.perform(save(body)).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_kb_chunks WHERE doc_id='storage-doc'",Long.class)).isEqualTo(1);
    }
    @Test void invalidIndexRowsRollBackDocument()throws Exception{
        var body=fixture();((com.fasterxml.jackson.databind.node.ObjectNode)body.path("lexical_rows").get(0)).put("doc_id","another-doc");
        mvc.perform(save(body)).andExpect(status().isUnprocessableEntity());
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_kb_documents WHERE doc_id='storage-doc'",Long.class)).isZero();
    }
    @Test void vectorSearchWithoutSourceAuthorityNeverTouchesMilvus()throws Exception{
        mvc.perform(post("/internal/python/data/vectors/evidence/search").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json")
            .content("{\"user_id\":\"storage-bob\",\"vector\":[1,0],\"top_k\":5,\"filters\":{\"doc_ids\":[\"storage-doc\"]}}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty());
    }
    @Test void largeEncryptedAttachmentRoundTripsOnlyThroughDatabase(){
        String actor="storage-alice";String batch=attachments.batch(actor,json.object().put("scope","draft")).path("id").asText();
        byte[] original=("Private attachment Ω evidence. ".repeat(10000)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String id=attachments.upload(actor,batch,"notes.txt","text/plain",original).path("id").asText();
        byte[] sealed=(byte[])persistence.blob(id).get("content");assertThat(sealed).hasSize(original.length+28);
        assertThat(attachments.content(attachments.owned(actor,id))).isEqualTo(original);
        assertThat(sealed).isNotEqualTo(original);
        var changed=new HashMap<>(attachments.owned(actor,id));changed.put("sha256","0".repeat(64));
        org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,()->attachments.content(changed));
    }
    @Test void departmentPolicyIsDatabaseOwnedAndSignalsAfterCommit()throws Exception{
        String path="/internal/persistence/objects/configuration/department-access";
        mvc.perform(get("/internal/python/data/documents/storage-doc").header("X-Backend-Internal-Token",INTERNAL).param("user_id","storage-bob")).andExpect(status().isNotFound());
        String value="{\"value\":{\"site\":\"example.atlassian.net\",\"departments\":{\"RAG\":{\"space_key\":\"RAG\",\"space_id\":\"1867781\"}},\"users\":{\"storage-bob\":{\"role\":\"supervisor\"}}}}";
        mvc.perform(put(path).header("X-Backend-Internal-Token",INTERNAL).header("X-Catalog-Token",PUBLISHER).contentType("application/json").content(value)).andExpect(status().isOk());
        assertThat(((List<?>)spaces.access("storage-bob",json.object()).get("allowed_doc_ids")).contains("storage-doc")).isTrue();
        mvc.perform(put(path).header("X-Backend-Internal-Token",INTERNAL).header("X-Catalog-Token",PUBLISHER).contentType("application/json").content("{\"value\":{}}")).andExpect(status().isOk());
        assertThat((List<?>)spaces.access("storage-bob",json.object()).get("allowed_doc_ids")).isEmpty();
    }
}
