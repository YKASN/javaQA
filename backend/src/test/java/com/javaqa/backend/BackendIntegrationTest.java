package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;


/** Real controllers/security/database/encryption; only the Python computation provider is controlled. */
@org.junit.jupiter.api.extension.ExtendWith(BackendIntegrationTest.SharedFixtureLifetime.class)
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:javaqa-test;DB_CLOSE_DELAY=-1",
    "javaqa.agent-api-key=test-agent-key","javaqa.agent-internal-token=0123456789abcdef0123456789abcdef",
    "javaqa.internal-token=backend-token-0123456789abcdef0123456789",
    "javaqa.sso-secret=sso-secret-0123456789abcdef0123456789",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s=",
    "javaqa.catalog-token=publisher-token-0123456789abcdef0123456789",
    "javaqa.simulator.token=simulator-token-0123456789abcdef0123456789",
    "javaqa.allow-dev-login=true","javaqa.performance-test-enabled=true","javaqa.sql-observation.enabled=true","javaqa.secure-cookies=false","server.servlet.session.cookie.secure=false",
    "javaqa.model-admission.enabled=true","javaqa.model-admission.max-active=1","javaqa.model-admission.max-queued=2","javaqa.model-admission.max-per-user=2","javaqa.model-admission.wait-ms=2000"})
@AutoConfigureMockMvc
class BackendIntegrationTest {
    static final String INTERNAL="backend-token-0123456789abcdef0123456789";
    static final String ORIGINAL="Original enterprise evidence.";
    static final ObjectMapper MAPPER=new ObjectMapper();
    static final AtomicReference<String> MODE=new AtomicReference<>("success");
    static final AtomicReference<JsonNode> LAST=new AtomicReference<>();
    static final AtomicReference<String> EXECUTION=new AtomicReference<>();
    static final AtomicInteger CALLS=new AtomicInteger();
    static final AtomicInteger EVIDENCE_CALLS=new AtomicInteger();
    static final AtomicInteger SOURCE_CALLS=new AtomicInteger();
    static final Path FILES;
    static final HttpServer PYTHON;
    static {
        try {
            FILES=Files.createTempDirectory("javaqa-java-tests-");
            PYTHON=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            PYTHON.createContext("/",exchange->{
                String path=exchange.getRequestURI().getPath();byte[] raw=exchange.getRequestBody().readAllBytes();
                String body=new String(raw,StandardCharsets.UTF_8),reply;int status=200;
                if(path.equals("/v1/generate")){
                    if(!"Bearer simulator-token-0123456789abcdef0123456789".equals(exchange.getRequestHeaders().getFirst("Authorization"))){status=403;reply="{}";}
                    else {var input=MAPPER.readTree(body);reply=MAPPER.writeValueAsString(Map.of("simulated",true,"request_id",input.path("request_id").asText(),"top_k_count",input.path("top_k").size(),"top_k_sha256",Json.hash("controlled-topk"),"answer","Synthetic text never saved","delay_actual_ms",3500,"delay_target_ms",3500));}
                }else if(!"Bearer test-agent-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                    || !"0123456789abcdef0123456789abcdef".equals(exchange.getRequestHeaders().getFirst("X-Agent-Internal-Token"))) {
                    status=403;reply="{}";
                }else if(path.endsWith("/retrieval/stream")){
                    LAST.set(MAPPER.readTree(body));EXECUTION.set(exchange.getRequestHeaders().getFirst("X-Backend-Execution-ID"));CALLS.incrementAndGet();
                    String hash=Json.hash(ORIGINAL);
                    var proof=MAPPER.createObjectNode().put("schema_version","evidence.provenance.v1").put("complete",true);
                    var dependencies=MAPPER.createArrayNode().add(MAPPER.createObjectNode().put("source_type","knowledge").put("doc_id","doc1").put("version",1).put("content_hash",hash));proof.set("dependencies",dependencies);
                    var citation=MAPPER.createObjectNode().put("citation_id",1).put("doc_id",MODE.get().equals("bad-citation")?"other":"doc1")
                        .put("chunk_id","doc1_chunk_0").put("title","Enterprise policy").put("snippet",ORIGINAL)
                        .put("source_type","knowledge").put("content_hash",hash).put("source_version",1).put("evidence_ref","ev_java_test");
                    var done=MAPPER.createObjectNode().put("status",MODE.get().equals("no-context")?"no_relevant_context":"success");done.set("evidence_provenance",proof);
                    reply="event: source\ndata: "+MAPPER.writeValueAsString(Map.of("evidence_provenance",proof))+"\n\n"
                        +"event: citations\ndata: "+MAPPER.writeValueAsString(List.of(citation))+"\n\n"
                        +"event: answer\ndata: {\"content\":\"Verified answer [1].\"}\n\n";
                    if(!MODE.get().equals("incomplete"))reply+="event: done\ndata: "+MAPPER.writeValueAsString(done)+"\n\n";
                    exchange.getResponseHeaders().set("Content-Type","text/event-stream");
                }else if(path.endsWith("/evidence/check")){
                    EVIDENCE_CALLS.incrementAndGet();
                    if(MODE.get().equals("revoked")){status=403;reply="{}";}else reply="{\"valid\":true}";
                }else if(path.endsWith("/performance/retrieve")){
                    JsonNode input=MAPPER.readTree(body);LAST.set(input);
                    EXECUTION.set(exchange.getRequestHeaders().getFirst("X-Backend-Execution-ID"));
                    if(MODE.get().startsWith("tool-overload")) {
                        status=429;reply=MAPPER.writeValueAsString(Map.of("detail",MODE.get().equals("tool-overload")?"tool_capacity_exhausted":MODE.get().equals("tool-overload-embedding")?"embedding_capacity_exhausted":"unknown_private_error"));
                    } else {
                        var value=MAPPER.createObjectNode().put("profile","performance-compute-v2").put("generation_called",false).put("status","success").put("weight_mode","fast").put("request_id",input.path("request_id").asText())
                            .put("access_policy","confluence_space_local").put("top_k_count",1).put("top_k_sha256",Json.hash("controlled-topk"));
                        value.set("evidence",MAPPER.createArrayNode().add(fixtureCitation()));value.set("evidence_provenance",fixtureProof());
                        value.set("observation",MAPPER.createObjectNode());value.set("timings",MAPPER.createObjectNode().put("python_compute_ms",10));
                        reply=MAPPER.writeValueAsString(value);
                    }
                }else if(path.endsWith("/files/parse")){
                    String id=exchange.getRequestHeaders().getFirst("X-Attachment-ID");
                    reply=MAPPER.writeValueAsString(Map.of("items",List.of(Map.of("attachment_id",id,"evidence_id",id+"_block_0","content",body,"source_type","document_text","confidence",1.0,"locator",Map.of()))));
                }else if(path.endsWith("/source")){
                    SOURCE_CALLS.incrementAndGet();
                    reply=MAPPER.writeValueAsString(Map.of("doc_id","doc1","content",ORIGINAL,"source_version",1,"content_hash",Json.hash(ORIGINAL)));
                }
                else if(path.endsWith("/model-info"))reply="{\"llm_model\":\"thinking-test\",\"fast_model\":\"fast-test\"}";
                else if(path.endsWith("/compaction-plan"))reply="{\"should_compact\":false}";
                else reply="{\"documents\":[]}";
                if(exchange.getResponseHeaders().getFirst("Content-Type")==null)exchange.getResponseHeaders().set("Content-Type","application/json");
                byte[] encoded=reply.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,encoded.length);
                try(var output=exchange.getResponseBody()){output.write(encoded);}
            });PYTHON.start();
        }catch(Exception error){throw new ExceptionInInitializerError(error);}
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){
        registry.add("javaqa.python-url",()->"http://127.0.0.1:"+PYTHON.getAddress().getPort());
        registry.add("javaqa.attachment-dir",FILES::toString);
        registry.add("javaqa.simulator.url",()->"http://127.0.0.1:"+PYTHON.getAddress().getPort());
    }
    static ObjectNode fixtureProof(){
        var proof=MAPPER.createObjectNode().put("schema_version","evidence.provenance.v1").put("complete",true);
        proof.set("dependencies",MAPPER.createArrayNode().add(MAPPER.createObjectNode().put("source_type","knowledge").put("doc_id","doc1").put("version",1).put("content_hash",Json.hash(ORIGINAL))));return proof;
    }
    static ObjectNode fixtureCitation(){
        return MAPPER.createObjectNode().put("citation_id",1).put("doc_id",MODE.get().equals("bad-citation")?"other":"doc1").put("chunk_id","doc1_chunk_0")
            .put("title","Enterprise policy").put("snippet",ORIGINAL).put("source_type","knowledge").put("content_hash",Json.hash(ORIGINAL)).put("source_version",1).put("evidence_ref","ev_java_test");
    }
    static ObjectNode fixtureAnswer(){
        var response=MAPPER.createObjectNode().put("status",MODE.get().equals("no-context")?"no_relevant_context":"success").put("answer","Verified answer [1].");
        response.set("evidence_provenance",fixtureProof());response.set("citations",MAPPER.createArrayNode().add(fixtureCitation()));return response;
    }
    @Autowired MockMvc mvc;
    @Autowired Store store;
    @Autowired Json json;
    @Autowired ChatService chats;
    @Autowired ChatOperations operations;
    @Autowired ExecutionRegistry executions;
    @Autowired ModelAdmission admission;
    @Autowired SpaceAccess spaces;
    @Autowired EvidenceAuthorization evidenceAuthorization;
    @Autowired MemoryService memoryService;
    @Autowired PersistenceMapper persistence;
    @BeforeEach void reset(){
        spaces.permissionsChanged();
        MODE.set("success");CALLS.set(0);LAST.set(null);EVIDENCE_CALLS.set(0);SOURCE_CALLS.set(0);
        for(String table:List.of("app_chat_history_inbox","app_chat_outbox","app_chat_events","app_chat_history_tombstones","app_chat_history_projection","app_attachment_blobs","app_revisions","app_attachments","app_batches","app_votes","app_snapshots","app_messages","app_chats","app_preferences","app_document_sources","app_space_grants","app_document_grants","app_sso_nonces","app_users"))store.db.update("DELETE FROM "+table);
        for(String user:List.of("alice","bob","admin","disabled"))store.db.update("INSERT INTO app_users(id,username,name,email,role,disabled) VALUES(?,?,?,?,?,?)",user,user,user,user+"@example.invalid",user.equals("admin")?"admin":"user",user.equals("disabled"));
        store.db.update("INSERT INTO app_document_grants(user_id,doc_id) VALUES('alice','doc1')");
        store.db.update("INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES('alice','example.atlassian.net','101',TRUE,0)");
        store.db.update("INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES('doc1','example.atlassian.net','101',TRUE,'1',?,'fixture',0)",Json.hash(ORIGINAL));
    }
    org.springframework.test.web.servlet.request.RequestPostProcessor csrfHeader(){return request->{request.setCookies(new jakarta.servlet.http.Cookie("csrf-token","test-csrf-token"));request.addHeader("x-csrf-token","test-csrf-token");return request;};}
    MockHttpSession session(String actor){var session=new MockHttpSession();session.setAttribute("actorId",actor);return session;}
    JsonNode body(MvcResult result)throws Exception{return MAPPER.readTree(result.getResponse().getContentAsString());}
    String create(MockHttpSession session)throws Exception{
        return body(mvc.perform(post("/api/chats").session(session).with(csrfHeader()).contentType("application/json").content("{\"input\":\"What is documented?\"}")).andExpect(status().isOk()).andReturn()).path("id").asText();
    }
    JsonNode chatRequest(MockHttpSession session,String id)throws Exception{
        JsonNode chat=body(mvc.perform(get("/api/chats/"+id).session(session)).andExpect(status().isOk()).andReturn());
        var body=MAPPER.createObjectNode();body.set("messages",chat.path("messages"));return body;
    }
    String answer(MockHttpSession session,String id,JsonNode body)throws Exception{
        MvcResult pending=mvc.perform(post("/api/chats/"+id).session(session).with(csrfHeader()).contentType("application/json").content(MAPPER.writeValueAsString(body)))
            .andExpect(request().asyncStarted()).andReturn();
        pending.getAsyncResult(10000);
        return mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
    @Test void browserIdentityAndCsrfCannotBeForged()throws Exception{
        mvc.perform(get("/api/chats").header("X-User-ID","alice")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/chats").session(session("alice")).contentType("application/json").content("{\"input\":\"Question\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/chats").session(session("disabled"))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/session")).andExpect(status().isOk()).andExpect(cookie().exists("csrf-token"));
    }
    @Test void developmentLoginUsesFixedServerIdentityAndNoAdminRole()throws Exception{
        var result=mvc.perform(post("/api/auth/dev-login").with(csrfHeader()).contentType("application/json").content("{\"userId\":\"admin\",\"role\":\"admin\"}")).andExpect(status().isOk()).andReturn();
        assertThat(body(result).path("user").path("id").asText()).isEqualTo("dev-user");
        assertThat(body(result).path("user").path("role").asText()).isEqualTo("user");
        mvc.perform(post("/api/auth/dev-login").with(csrfHeader()).with(req->{req.setRemoteAddr("192.0.2.1");return req;})).andExpect(status().isNotFound());
    }
    @Test void internalAuthorityRequiresSeparateSecretAndNeverGrantsAdminBypass()throws Exception{
        String body="{\"user_id\":\"alice\",\"doc_ids\":[\"doc1\",\"other\"]}";
        mvc.perform(post("/internal/python/access").contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.allowed_doc_ids[0]").value("doc1"));
        store.db.update("DELETE FROM app_space_grants");spaces.permissionsChanged();
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content(body)).andExpect(jsonPath("$.allowed_doc_ids").isEmpty());
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"admin\"}")).andExpect(jsonPath("$.allowed_doc_ids").isEmpty());
    }
    @Test void chatSendsOnlyServerMemoryAndPersistsVerifiedAnswer()throws Exception{
        var session=session("alice");String id=create(session);ObjectNode body=(ObjectNode)chatRequest(session,id);
        body.put("user_id","bob");body.set("memory_context",MAPPER.readTree("{\"actor\":{\"user_id\":\"bob\"}}"));
        String stream=answer(session,id,body);
        assertThat(stream).contains("Verified answer [1].","ev_java_test","data: [DONE]");
        assertThat(LAST.get().path("user_id").asText()).isEqualTo("alice");
        assertThat(LAST.get().path("memory_context").path("actor").path("user_id").asText()).isEqualTo("alice");
        assertThat(LAST.get().path("memory_context").path("authorization").asText()).isEqualTo("java-history-text-v1");
        assertThat(LAST.get().path("memory_context").path("provenance_complete").asBoolean()).isFalse();
        assertThat(EXECUTION.get()).isNotBlank();assertThat(store.messages(id)).hasSize(2);
        JsonNode saved=body(mvc.perform(get("/api/chats/"+id).session(session)).andReturn());
        assertThat(saved.path("messages").get(1).path("parts").get(0).path("text").asText()).isEqualTo("Verified answer [1].");
    }
    @Test void rejectedAndIncompleteAnswersAreNeverSaved()throws Exception{
        for(String mode:List.of("bad-citation","incomplete","no-context")){
            MODE.set(mode);var session=session("alice");String id=create(session);
            String stream=answer(session,id,chatRequest(session,id));
            assertThat(store.messages(id)).hasSize(1);assertThat(store.flag(store.owned("alice",id),"busy")).isFalse();
            if(mode.equals("no-context"))assertThat(stream).contains("no_relevant_context");else assertThat(stream).contains("\"type\":\"error\"");
        }
    }
    @Test void storedSnapshotsRemainReadableButReaderRechecksCurrentSources()throws Exception{
        var session=session("alice");String id=create(session);answer(session,id,chatRequest(session,id));
        String assistant=store.str(store.messages(id).get(1),"id");
        mvc.perform(get("/api/messages/"+assistant+"/evidence/ev_java_test").session(session)).andExpect(status().isOk());
        assertThat(EVIDENCE_CALLS.get()).isZero();assertThat(SOURCE_CALLS.get()).isZero();
        store.db.update("DELETE FROM app_space_grants WHERE user_id='alice'");spaces.permissionsChanged();
        mvc.perform(get("/api/chats/"+id).session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.messages.length()").value(2));
        mvc.perform(get("/api/messages/"+assistant+"/evidence/ev_java_test").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/api/chats/"+id).session(session("bob"))).andExpect(status().isNotFound());
    }
    @Test void directoryUsesJavaSpaceMetadataAndDoesNotCallPython()throws Exception{
        store.db.update("UPDATE app_document_sources SET title='Review policy',space_label='RAG' WHERE doc_id='doc1'");
        mvc.perform(get("/api/documents").session(session("alice"))).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].title").value("Review policy")).andExpect(jsonPath("$[0].space_id").value("101"));
        mvc.perform(get("/api/documents").session(session("bob"))).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/documents").session(session("admin"))).andExpect(jsonPath("$.length()").value(0));
        assertThat(LAST.get()).isNull();assertThat(SOURCE_CALLS.get()).isZero();
        store.db.update("UPDATE app_document_sources SET active=FALSE WHERE doc_id='doc1'");
        mvc.perform(get("/api/documents").session(session("alice"))).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void readerAndMemoryAcceptOldEnterpriseEvidenceWithoutPythonValidation()throws Exception{
        var session=session("alice");String id=create(session);answer(session,id,chatRequest(session,id));
        var saved=store.messages(id).get(1);String assistant=store.str(saved,"id");
        JsonNode dependencies=chats.proof(json.read(store.str(saved,"parts"))).path("dependencies");
        var snapshot=json.object().put("provenance_complete",true).put("covered_to_sequence",2);
        snapshot.set("source_dependencies",dependencies);
        store.db.update("INSERT INTO app_snapshots(chat_id,revision,version,payload) VALUES(?,1,1,?)",id,json.write(snapshot));
        store.db.update("UPDATE app_document_sources SET source_version='2',content_hash=? WHERE doc_id='doc1'",Json.hash("Updated body"));
        assertThat(memoryService.snapshot("alice",id,1).isNull()).isFalse();
        mvc.perform(get("/api/messages/"+assistant+"/evidence/ev_java_test").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.source.read_status").value("saved_evidence_excerpt"))
            .andExpect(jsonPath("$.source.content").value(ORIGINAL)).andExpect(jsonPath("$.source.source_version").value(1));
        assertThat(EVIDENCE_CALLS.get()).isZero();assertThat(SOURCE_CALLS.get()).isZero();
        store.db.update("UPDATE app_document_sources SET active=FALSE WHERE doc_id='doc1'");
        assertThat(memoryService.snapshot("alice",id,1).isNull()).isTrue();
        assertThatThrownBy(()->evidenceAuthorization.verify("alice",id,dependencies)).hasMessage("source_not_found");
    }
    @Test void favouritesBranchesAndEditingStayOwnerBound()throws Exception{
        var alice=session("alice");String id=create(alice);answer(alice,id,chatRequest(alice,id));String assistant=store.str(store.messages(id).get(1),"id");
        mvc.perform(post("/api/messages/"+assistant+"/feedback").session(alice).with(csrfHeader()).contentType("application/json").content("{\"isFavorite\":true}")).andExpect(status().isOk());
        mvc.perform(get("/api/chats/favorites").session(alice)).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(post("/api/chats/"+id+"/branch").session(session("bob")).with(csrfHeader()).contentType("application/json").content("{\"messages\":[{\"id\":\""+assistant+"\"}]}" )).andExpect(status().isNotFound());
        mvc.perform(post("/api/chats/"+id+"/branch").session(alice).with(csrfHeader()).contentType("application/json").content("{\"messages\":[{\"id\":\""+assistant+"\",\"text\":\"Forged replacement\"}]}" )).andExpect(status().isOk());
        mvc.perform(delete("/api/chats/messages/"+assistant).session(alice).with(csrfHeader()).contentType("application/json").content("{\"chatId\":\""+id+"\"}" )).andExpect(status().isOk());
        assertThat(store.messages(id)).hasSize(1);assertThat(store.number(store.owned("alice",id),"revision")).isEqualTo(2);
    }
    @Test void cancelledOrLoggedOutExecutionsFailAtTheNextPythonCallback()throws Exception{
        var session=session("alice");String id=create(session);var turn=chats.prepare("alice",id,chatRequest(session,id),session);
        var callback=post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).header("X-Backend-Execution-ID",turn.execution()).header("X-Backend-Execution-Token",turn.token()).contentType("application/json").content("{\"user_id\":\"alice\",\"doc_ids\":[]}");
        mvc.perform(callback).andExpect(status().isOk());
        operations.cancel("alice",id);mvc.perform(callback).andExpect(status().isConflict());executions.release(turn.execution());
        var again=chats.prepare("alice",id,chatRequest(session,id),session);session.invalidate();
        assertThatThrownBy(()->executions.check(again.execution(),again.token(),"alice")).isInstanceOf(ApiException.class).hasMessage("session_expired");executions.release(again.execution());
    }
    @Test void attachmentsAreEncryptedOwnerScopedVersionedAndBoundToChats()throws Exception{
        var alice=session("alice");
        String batch=body(mvc.perform(post("/api/attachment-batches").session(alice).with(csrfHeader()).contentType("application/json").content("{\"scope\":\"draft\"}")).andExpect(status().isOk()).andReturn()).path("id").asText();
        String original="Private attachment evidence.";
        String id=body(mvc.perform(post("/api/attachment-batches/"+batch+"/files").session(alice).with(csrfHeader()).header("X-File-Name-B64",Base64.getUrlEncoder().withoutPadding().encodeToString("notes.txt".getBytes(StandardCharsets.UTF_8))).contentType("text/plain").content(original)).andExpect(status().isOk()).andReturn()).path("id").asText();
        long deadline=Json.now()+5000;while(Json.now()<deadline && store.str(store.one("SELECT * FROM app_attachments WHERE id=?",id),"status").equals("parsing"))Thread.sleep(20);
        mvc.perform(get("/api/attachments/"+id).session(alice)).andExpect(jsonPath("$.status").value("ready"));
        assertThat(new String((byte[])persistence.blob(id).get("content"),StandardCharsets.UTF_8)).doesNotContain(original);
        assertThat(Files.exists(FILES.resolve(id+".blob"))).isFalse();
        mvc.perform(get("/api/attachments/"+id+"/content").session(alice)).andExpect(content().string(original));
        mvc.perform(get("/api/attachments/"+id+"/content").session(session("bob"))).andExpect(status().isNotFound());
        String chat=body(mvc.perform(post("/api/chats").session(alice).with(csrfHeader()).contentType("application/json").content("{\"input\":\"Read this file\",\"attachment_ids\":[\""+id+"\"]}" )).andExpect(status().isOk()).andReturn()).path("id").asText();
        mvc.perform(get("/internal/python/attachments/"+id).header("X-Backend-Internal-Token",INTERNAL).param("user_id","alice").param("chat_id",chat)).andExpect(status().isOk());
        mvc.perform(get("/internal/python/attachments/"+id).header("X-Backend-Internal-Token",INTERNAL).param("user_id","alice").param("chat_id","other")).andExpect(status().isNotFound());
        var dependency=json.object().put("doc_id",id).put("source_type","attachment").put("version",1)
            .put("content_kind","file").put("content_hash",Json.hash(original));
        var attachmentDependencies=json.array().add(dependency);
        evidenceAuthorization.verify("alice",chat,attachmentDependencies);
        String otherChat=create(alice);
        assertThatThrownBy(()->evidenceAuthorization.verify("alice",otherChat,attachmentDependencies)).hasMessage("attachment_not_found");
        assertThatThrownBy(()->evidenceAuthorization.verify("bob",chat,attachmentDependencies)).isInstanceOf(ApiException.class);
        store.db.update("UPDATE app_attachments SET expires_at=0 WHERE id=?",id);
        assertThatThrownBy(()->evidenceAuthorization.verify("alice",chat,attachmentDependencies)).hasMessage("attachment_expired");
        store.db.update("UPDATE app_attachments SET expires_at=? WHERE id=?",Instant.now().getEpochSecond()+86400,id);
        mvc.perform(patch("/api/attachments/"+id+"/evidence/"+id+"_block_0").session(alice).with(csrfHeader()).contentType("application/json").content("{\"expected_version\":1,\"corrected_content\":\"Corrected attachment evidence.\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.evidence_version").value(2));
        assertThatThrownBy(()->evidenceAuthorization.verify("alice",chat,attachmentDependencies)).hasMessage("document_version_changed");
        mvc.perform(get("/api/attachments/"+id+"/content").session(alice).param("expected_version","1")).andExpect(status().isConflict());
        ArrayNode unresolved=(ArrayNode)json.read(store.str(store.one("SELECT * FROM app_attachments WHERE id=?",id),"evidence"));
        unresolved.add(json.object().put("evidence_id","unreviewed").put("content","OCR needs review").put("confidence",0.3));
        store.db.update("UPDATE app_attachments SET evidence=?,status='needs_review' WHERE id=?",json.write(unresolved),id);
        mvc.perform(patch("/api/attachments/"+id+"/evidence/"+id+"_block_0").session(alice).with(csrfHeader()).contentType("application/json").content("{\"expected_version\":2,\"corrected_content\":\"Reviewed first block again.\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_review"));
        store.db.update("UPDATE app_attachments SET expires_at=1 WHERE id=?",id);mvc.perform(get("/api/attachments/"+id).session(alice)).andExpect(status().isNotFound());
    }
    @Test void retiredFeaturesAndGlobalModelMutationHaveNoRoutes()throws Exception{
        var alice=session("alice");
        for(String path:List.of("/api/topics","/api/library","/api/research/jobs","/api/admin/users"))mvc.perform(get(path).session(alice)).andExpect(status().isNotFound());
        mvc.perform(post("/api/settings/llm/save").session(alice).with(csrfHeader()).contentType("application/json").content("{}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/attachment-batches").session(alice).with(csrfHeader()).contentType("application/json").content("{\"scope\":\"topic\"}")).andExpect(status().isUnprocessableEntity());
    }
    @Test void ssoGatewayRequiresValidSignatureAndRejectsReplay()throws Exception{
        String body="{\"email\":\"new@example.invalid\",\"name\":\"New User\",\"role\":\"admin\",\"userId\":\"new-user\",\"username\":\"new\"}";
        String timestamp=Long.toString(Instant.now().getEpochSecond()),nonce=Json.id().replace("-","");
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec("sso-secret-0123456789abcdef0123456789".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String signature=HexFormat.of().formatHex(mac.doFinal((timestamp+"\n"+nonce+"\n"+body).getBytes(StandardCharsets.UTF_8)));
        mvc.perform(post("/api/auth/sso/login").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        var login=post("/api/auth/sso/login").contentType("application/json").content(body).header("X-SSO-Timestamp",timestamp).header("X-SSO-Nonce",nonce).header("X-SSO-Signature",signature);
        mvc.perform(login).andExpect(status().isOk()).andExpect(jsonPath("$.user.role").value("user"));
        mvc.perform(login).andExpect(status().isUnauthorized());
    }
    @Test void preferencesAndVoteRemovalMatchTheBrowserContract()throws Exception{
        var alice=session("alice");String id=create(alice);String message=store.str(store.messages(id).getFirst(),"id");
        mvc.perform(post("/api/settings").session(alice).with(csrfHeader()).contentType("application/json").content("{\"theme\":\"dark\",\"nickname\":\"Alice\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/settings").session(alice)).andExpect(jsonPath("$.nickname").value("Alice"));
        mvc.perform(get("/api/settings").session(session("bob"))).andExpect(jsonPath("$.nickname").value(""));
        mvc.perform(post("/api/chats/votes/"+id).session(alice).with(csrfHeader()).contentType("application/json").content("{\"messageId\":\""+message+"\",\"isUpvoted\":true}")).andExpect(status().isOk());
        mvc.perform(post("/api/chats/votes/"+id).session(alice).with(csrfHeader()).contentType("application/json").content("{\"messageId\":\""+message+"\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/chats/votes/"+id).session(alice)).andExpect(jsonPath("$").isEmpty());
    }
    @Test void anOldFailedUserMessageCannotAppendAnAnswerAfterNewerMessages()throws Exception{
        var alice=session("alice");String id=create(alice);JsonNode original=chatRequest(alice,id);
        store.addMessage(id,"newer-input","user",chats.userParts("alice",id,"A newer question",List.of(),List.of(),true),1);
        mvc.perform(post("/api/chats/"+id).session(alice).with(csrfHeader()).contentType("application/json").content(MAPPER.writeValueAsString(original))).andExpect(status().isConflict());
        assertThat(CALLS.get()).isZero();
    }
    @Test void cancellingAnIdleChatInvalidatesAllNonExclusiveProbeHandles()throws Exception{
        var alice=session("alice");String id=create(alice);
        int revision=store.number(store.owned("alice",id),"revision");
        executions.registerProbe("probe-a","alice",id,revision,"token-a",alice);
        executions.registerProbe("probe-b","alice",id,revision,"token-b",alice);
        try {
            executions.check("probe-a","token-a","alice");
            mvc.perform(post("/api/chats/"+id+"/cancel").session(session("bob")).with(csrfHeader())).andExpect(status().isNotFound());
            executions.check("probe-a","token-a","alice");
            mvc.perform(post("/api/chats/"+id+"/cancel").session(alice).with(csrfHeader())).andExpect(status().isOk());
            assertThatThrownBy(()->executions.check("probe-a","token-a","alice")).isInstanceOf(ApiException.class).hasMessage("execution_cancelled");
            assertThatThrownBy(()->executions.check("probe-b","token-b","alice")).isInstanceOf(ApiException.class).hasMessage("execution_cancelled");
            assertThat(store.flag(store.owned("alice",id),"busy")).isFalse();
        } finally {executions.release("probe-a");executions.release("probe-b");}
    }
    @Test void performanceProbeIsSessionBoundReadOnlyAndExplicitlyEnabled()throws Exception{
        var alice=session("alice");String id=create(alice);
        String input="{\"chat_id\":\""+id+"\",\"query\":\"What is the deadline?\",\"top_k\":2,\"user_id\":\"bob\"}";
        mvc.perform(post("/api/performance/ask").session(alice).contentType("application/json").content(input)).andExpect(status().isForbidden());
        mvc.perform(post("/api/performance/ask").session(alice).with(csrfHeader()).contentType("application/json").content(input)).andExpect(status().isOk()).andExpect(jsonPath("$.persisted").value(false)).andExpect(jsonPath("$.timings.java_python_rpc_ms").isNumber());
        mvc.perform(get("/api/performance/runtime")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/performance/runtime").session(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.scope").value("single-java-instance"))
              .andExpect(jsonPath("$.sql_observation_enabled").value(true)).andExpect(jsonPath("$.sql.categories").isMap()).andExpect(jsonPath("$.jdbc.maximum").isNumber())
            .andExpect(jsonPath("$.admission.active").value(0)).andExpect(jsonPath("$.admission.queued").value(0))
            .andExpect(jsonPath("$.python_rpc.outcomes.success").isNumber()).andExpect(jsonPath("$.jdbc.waiting").isNumber());
        assertThat(LAST.get().path("user_id").asText()).isEqualTo("alice");assertThat(EXECUTION.get()).isNotBlank();
        assertThat(store.messages(id)).hasSize(1);assertThat(store.flag(store.owned("alice",id),"busy")).isFalse();
        mvc.perform(post("/api/performance/ask").session(session("bob")).with(csrfHeader()).contentType("application/json").content(input)).andExpect(status().isNotFound());
        var disabled=new PerformanceController(null,null,new BackendProperties("","","","","",false,true,"127.0.0.1","","",false),null);
        assertThatThrownBy(()->disabled.ask(null,null,null)).isInstanceOf(ApiException.class).hasMessage("not_found");
        var hidden=new RuntimeObservationController(new BackendProperties("","","","","",false,true,"127.0.0.1","","",false),null,null,null,null);
        assertThatThrownBy(hidden::snapshot).isInstanceOf(ApiException.class).hasMessage("not_found");
    }
    @Test void performanceToolCapacityPreservesOnlyKnownOverloadCode()throws Exception{
        var alice=session("alice");String id=create(alice);
        String input=MAPPER.writeValueAsString(Map.of("chat_id",id,"query","What is the deadline?","top_k",2));
        for(String mode:List.of("tool-overload","tool-overload-embedding","tool-overload-unknown")) {
            MODE.set(mode);
            try {
                mvc.perform(post("/api/performance/ask").session(alice).with(csrfHeader()).contentType("application/json").content(input))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.message").value(mode.equals("tool-overload")?"tool_capacity_exhausted":mode.equals("tool-overload-embedding")?"embedding_capacity_exhausted":"python_request_rejected"));
                assertThat(admission.snapshot()).containsEntry("active",0).containsEntry("queued",0);
            }finally{MODE.set("success");}
        }
    }
    @Test void queuedHttpProbesRespectCancellationAndLogoutBeforeCallingPython()throws Exception{
        for(String action:List.of("cancel","logout")){
            var alice=session("alice");String id=create(alice);
            String input="{\"chat_id\":\""+id+"\",\"query\":\"What is the deadline?\",\"top_k\":2}";
            var held=admission.acquire("test-holder",()->{});
            var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
            LAST.set(null);
            try {
                var request=pool.submit(()->mvc.perform(post("/api/performance/ask").session(alice).with(csrfHeader()).contentType("application/json").content(input)).andReturn());
                long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
                while(admission.snapshot().get("queued").equals(0) && System.nanoTime()<until)Thread.sleep(5);
                assertThat(admission.snapshot().get("queued")).isEqualTo(1);
                if(action.equals("cancel"))mvc.perform(post("/api/chats/"+id+"/cancel").session(alice).with(csrfHeader())).andExpect(status().isOk());
                else alice.invalidate();
                var result=request.get(2,java.util.concurrent.TimeUnit.SECONDS);
                assertThat(result.getResponse().getStatus()).isEqualTo(action.equals("cancel")?409:401);
                assertThat(LAST.get()).isNull();
                assertThat(admission.snapshot()).containsEntry("queued",0).containsEntry("active",1);
            }finally{held.close();pool.close();}
            assertThat(admission.snapshot()).containsEntry("active",0).containsEntry("tracked_users",0);
        }
    }
    @Test void saturatedNormalChatStreamsReadableErrorAndRecoversBusyState()throws Exception{
        var alice=session("alice");String id=create(alice);var input=chatRequest(alice,id);
        var held=admission.acquire("holder",()->{});var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        try{
            for(String actor:List.of("wait-one","wait-two"))pool.submit(()->{try(var lease=admission.acquire(actor,()->{})){}catch(ApiException ignored){}});
            long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
            while(!admission.snapshot().get("queued").equals(2) && System.nanoTime()<until)Thread.sleep(5);
            assertThat(admission.snapshot().get("queued")).isEqualTo(2);LAST.set(null);
            var response=mvc.perform(post("/api/chats/"+id).session(alice).with(csrfHeader()).contentType("application/json").content(MAPPER.writeValueAsString(input)))
                .andExpect(request().asyncStarted()).andReturn();
            var finished=mvc.perform(asyncDispatch(response)).andExpect(status().isOk()).andReturn();
            assertThat(finished.getResponse().getContentAsString()).contains("The service is busy. Please try again shortly.").doesNotContain("model_capacity_full");
            assertThat(store.flag(store.owned("alice",id),"busy")).isFalse();assertThat(store.messages(id)).hasSize(1);assertThat(LAST.get()).isNull();
        }finally{held.close();pool.close();}
    }
    static class SharedFixtureLifetime implements org.junit.jupiter.api.extension.BeforeAllCallback {
        @Override public void beforeAll(org.junit.jupiter.api.extension.ExtensionContext context){
            context.getRoot().getStore(org.junit.jupiter.api.extension.ExtensionContext.Namespace.create(BackendIntegrationTest.class))
                .getOrComputeIfAbsent("shared-python",key->(org.junit.jupiter.api.extension.ExtensionContext.Store.CloseableResource)BackendIntegrationTest::stop);
        }
    }
    static void stop()throws Exception{
        PYTHON.stop(0);
        Path target=FILES.toAbsolutePath().normalize(),parent=Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        if(!target.getParent().equals(parent) || !target.getFileName().toString().startsWith("javaqa-java-tests-"))throw new IllegalStateException("unexpected_test_cleanup_path");
        if(Files.exists(target))try(var paths=Files.walk(target)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
    }

    org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder catalog(String action,String body){
        return post("/internal/python/catalog/"+action).header("X-Backend-Internal-Token",INTERNAL)
            .header("X-Catalog-Token","publisher-token-0123456789abcdef0123456789").contentType("application/json").content(body);
    }
    @Test void permissionSnapshotChangesOnlyOnExplicitSignal()throws Exception{
        var allowed=spaces.readableSpaces("alice");assertThat(allowed).isNotEmpty();
        store.db.update("UPDATE app_space_grants SET can_read=FALSE WHERE user_id='alice'");
        assertThat(spaces.readableSpaces("alice")).isEqualTo(allowed);
        mvc.perform(catalog("permissions-changed","{}")).andExpect(status().isOk());
        assertThat(spaces.readableSpaces("alice")).isEmpty();
        mvc.perform(post("/internal/python/catalog/permissions-changed").header("X-Backend-Internal-Token",INTERNAL)).andExpect(status().isForbidden());
    }
    @Test void spaceGrantsAreFreshAndScopedWithoutLegacyWildcardOrAdminBypass()throws Exception{
        store.db.update("INSERT INTO app_document_grants(user_id,doc_id) VALUES('*','unknown')");
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"alice\"}"))
            .andExpect(jsonPath("$.policy").value("confluence_space_local")).andExpect(jsonPath("$.allowed_doc_ids.length()").value(1))
            .andExpect(jsonPath("$.sources.doc1.space_id").value("101"));
        mvc.perform(catalog("grants","{\"grants\":[{\"user_id\":\"alice\",\"site\":\"example.atlassian.net\",\"space_id\":\"101\",\"can_read\":false}]} ")).andExpect(status().isOk());
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"alice\"}"))
            .andExpect(jsonPath("$.allowed_doc_ids").isEmpty());
        store.db.update("INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES('bob','other.atlassian.net','101',TRUE,0)");
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"bob\"}"))
            .andExpect(jsonPath("$.allowed_doc_ids").isEmpty());
    }
    @Test void publishingMovesSourcesFailClosedAndRejectsStaleCommit()throws Exception{
        String source="{\"sources\":[{\"doc_id\":\"doc1\",\"site\":\"example.atlassian.net\",\"space_id\":\"202\",\"source_version\":\"2\",\"content_hash\":\""+Json.hash(ORIGINAL)+"\"}]}";
        var first=body(mvc.perform(catalog("stage",source)).andExpect(status().isOk()).andReturn());
        String old=first.path("tokens").path("doc1").asText();
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"alice\"}"))
            .andExpect(jsonPath("$.allowed_doc_ids").isEmpty());
        var second=body(mvc.perform(catalog("stage",source)).andExpect(status().isOk()).andReturn());
        mvc.perform(catalog("commit","{\"sources\":[{\"doc_id\":\"doc1\",\"sync_token\":\""+old+"\"}]}"))
            .andExpect(status().isConflict());
        mvc.perform(catalog("commit","{\"sources\":[{\"doc_id\":\"doc1\",\"sync_token\":\""+second.path("tokens").path("doc1").asText()+"\"}]}"))
            .andExpect(status().isOk());
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"alice\"}"))
            .andExpect(jsonPath("$.allowed_doc_ids").isEmpty());
        mvc.perform(catalog("grants","{\"grants\":[{\"user_id\":\"alice\",\"site\":\"example.atlassian.net\",\"space_id\":\"202\",\"can_read\":true}]}"))
            .andExpect(status().isOk());
        mvc.perform(post("/internal/python/access").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"user_id\":\"alice\"}"))
            .andExpect(jsonPath("$.allowed_doc_ids[0]").value("doc1"));
    }
    @Test void readServiceTokenCannotMaintainCatalogAndBadBatchRollsBack()throws Exception{
        mvc.perform(post("/internal/python/catalog/deactivate").header("X-Backend-Internal-Token",INTERNAL).contentType("application/json").content("{\"doc_ids\":[\"doc1\"]}"))
            .andExpect(status().isForbidden());
        String good="{\"doc_id\":\"doc1\",\"site\":\"example.atlassian.net\",\"space_id\":\"202\",\"source_version\":\"2\",\"content_hash\":\""+Json.hash(ORIGINAL)+"\"}";
        mvc.perform(catalog("stage","{\"sources\":["+good+",{\"doc_id\":\"bad\"}]}"))
            .andExpect(status().isUnprocessableEntity());
        assertThat(store.flag(store.one("SELECT * FROM app_document_sources WHERE doc_id='doc1'"),"active")).isTrue();
    }
}
