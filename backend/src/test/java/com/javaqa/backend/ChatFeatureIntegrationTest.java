package com.javaqa.backend;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Re-run the existing HTTP/security suite with the actual cache and async write path enabled. */
@EnabledIfSystemProperty(named="chat.redis.port",matches="\\d+")
@TestPropertySource(properties={"spring.datasource.url=jdbc:h2:mem:javaqa-chat-feature-tests;DB_CLOSE_DELAY=-1",
    "javaqa.chat-history.mode=async","javaqa.chat-cache.context-enabled=true","javaqa.chat-cache.detail-enabled=true",
    "javaqa.chat-cache.metadata-enabled=true","javaqa.chat-cache.negative-enabled=true","javaqa.chat-cache.redisson-enabled=true",
    "javaqa.chat-cache.bloom-mode=shadow","javaqa.chat-cache.namespace=javaqa:feature-test:chat:v2"})
class ChatFeatureIntegrationTest extends BackendIntegrationTest {
    @DynamicPropertySource static void cacheProperties(DynamicPropertyRegistry registry){
        registry.add("spring.data.redis.port",()->Integer.getInteger("chat.redis.port"));
    }
    @Autowired ChatCaches caches;
    @Autowired ChatHistory history;
    @Test void contextProbeUsesNormalOwnershipCsrfAndNeverPersistsOrComputes()throws Exception{
        var alice=session("alice");String chat=create(alice);
        var input=json.object().put("chat_id",chat).put("weight_mode","fast");
        int calls=CALLS.get();int before=store.messages(chat).size();
        var first=mvc.perform(post("/api/performance/context").session(alice).with(csrfHeader()).contentType("application/json").content(json.write(input)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.profile").value("java-chat-context-v2"))
            .andExpect(jsonPath("$.persisted").value(false)).andExpect(jsonPath("$.generation_called").value(false)).andReturn();
        var second=mvc.perform(post("/api/performance/context").session(alice).with(csrfHeader()).contentType("application/json").content(json.write(input))).andExpect(status().isOk()).andReturn();
        assertThat(body(first).path("context_sha256")).isEqualTo(body(second).path("context_sha256"));
        assertThat(body(second).path("cache_enabled").asBoolean()).isTrue();
        assertThat(body(second).path("legacy_cache_maintenance").asBoolean()).isFalse();
        assertThat(body(second).path("cache_metrics").path("hit").asLong()).isGreaterThan(body(first).path("cache_metrics").path("hit").asLong());
        assertThat(caches.metrics().getOrDefault("hit",0L)).isPositive();assertThat(CALLS.get()).isEqualTo(calls);assertThat(store.messages(chat)).hasSize(before);
        mvc.perform(post("/api/performance/context").session(session("bob")).with(csrfHeader()).contentType("application/json").content(json.write(input))).andExpect(status().isNotFound());
        mvc.perform(post("/api/performance/context").session(alice).contentType("application/json").content(json.write(input))).andExpect(status().isForbidden());
    }
    @Test void optInContextDiagnosticsPreserveContentAndClearScope()throws Exception{
        var alice=session("alice");String chat=create(alice);var input=json.object().put("chat_id",chat).put("weight_mode","fast");
        var before=mvc.perform(post("/api/performance/context").session(alice).with(csrfHeader()).contentType("application/json").content(json.write(input))).andExpect(status().isOk()).andReturn();
        String old=System.getProperty("javaqa.context.diagnostics");
        try{
            System.setProperty("javaqa.context.diagnostics","true");
            var traced=mvc.perform(post("/api/performance/context").session(alice).with(csrfHeader()).contentType("application/json").content(json.write(input))).andExpect(status().isOk()).andReturn();
            assertThat(body(traced).path("context_sha256")).isEqualTo(body(before).path("context_sha256"));
            assertThat(body(traced).path("diagnostics_ms").has(caches.fastRead?"redis_fetch_maintain":"redis_fetch")).isTrue();
            assertThat(body(traced).path("diagnostics_jvm").path("heap_used_bytes").asLong()).isPositive();
            assertThat(ContextTrace.snapshot()).isEmpty();
        }finally{if(old==null)System.clearProperty("javaqa.context.diagnostics");else System.setProperty("javaqa.context.diagnostics",old);}
        assertThat(ContextTrace.snapshot()).isEmpty();
    }
    @Test void acceptedAssistantRemainsJournalOnlyUntilBusinessReadAndCanBeReferenced()throws Exception{
        var alice=session("alice");String chat=create(alice);var request=chatRequest(alice,chat);
        var turn=chats.prepare("alice",chat,request,alice);
        var parts=json.array().add(json.object().put("type","text").put("text","Controlled verified history record."));
        parts.add(chats.part("data-evidence-provenance",fixtureProof()));
        chats.persist(turn,parts);
        assertThat(store.db.queryForList("SELECT id FROM app_messages WHERE id=?",turn.assistant())).isEmpty();
        assertThat(store.db.queryForList("SELECT event_id FROM app_chat_events WHERE message_id=?",turn.assistant())).hasSize(1);
        // A pure authority check must not accidentally project asynchronous history.
        store.owned("alice",chat);executions.check(turn.execution(),turn.token(),"alice");
        assertThat(store.db.queryForList("SELECT id FROM app_messages WHERE id=?",turn.assistant())).isEmpty();
        mvc.perform(post("/api/messages/"+turn.assistant()+"/feedback").session(alice).with(csrfHeader()).contentType("application/json").content("{\"isFavorite\":true}"))
            .andExpect(status().isOk());
        assertThat(store.flag(store.messageRow(turn.assistant()),"is_favorite")).isTrue();
        mvc.perform(post("/api/chats/votes/"+chat).session(alice).with(csrfHeader()).contentType("application/json")
            .content(json.write(Map.of("messageId",turn.assistant(),"isUpvoted",true)))).andExpect(status().isOk());
        assertThat(history.stats().get("pending")).isZero();executions.release(turn.execution());
    }
    @Test void publicToPrivateAndNegativeCachesDoNotCrossActors()throws Exception{
        var alice=session("alice");var bob=session("bob");String chat=create(alice);
        mvc.perform(get("/api/chats/"+chat).session(bob)).andExpect(status().isNotFound());
        operations.mutate("alice",chat,"visibility","public");
        mvc.perform(get("/api/chats/"+chat).session(bob)).andExpect(status().isOk());
        operations.mutate("alice",chat,"visibility","private");
        mvc.perform(get("/api/chats/"+chat).session(bob)).andExpect(status().isNotFound());
        mvc.perform(get("/api/chats/"+chat).session(alice)).andExpect(status().isOk());
    }
    @Test void successiveTurnsReuseCommittedWindowWithoutHistorySqlReload()throws Exception{
        long sqlBefore=caches.metrics().getOrDefault("context_sql_load",0L);
        var alice=session("alice");String chat=create(alice);
        assertThat(answer(alice,chat,chatRequest(alice,chat))).contains("Verified answer");
        var next=json.object();next.set("messages",json.array().add(json.object().put("id","followup-"+UUID.randomUUID()).put("role","user")
            .set("parts",json.array().add(json.object().put("type","text").put("text","Who approves the follow-up?")))));
        var turn=chats.prepare("alice",chat,next,alice);
        var memory=chats.request(turn).path("memory_context");
        assertThat(memory.path("tail").size()).isEqualTo(2);
        assertThat(caches.metrics().getOrDefault("context_sql_load",0L)).isEqualTo(sqlBefore);
        operations.cancel("alice",chat);executions.release(turn.execution());
    }
    @Test void migratedVersionZeroDoesNotMeanAnEmptyConversation()throws Exception{
        String chat="legacy-"+UUID.randomUUID();var alice=session("alice");
        store.db.update("INSERT INTO app_chats(id,owner_id,title,created_at,updated_at) VALUES(?,'alice','Legacy conversation',0,0)",chat);
        var old=chats.userParts("alice",chat,"Keep the migrated conversation context.",List.of(),List.of(),true);
        store.db.update("INSERT INTO app_messages(id,chat_id,seq,revision,role,parts,created_at) VALUES(?,?,1,1,'user',?,0)",chat+":old",chat,json.write(old));
        var next=json.object();next.set("messages",json.array().add(json.object().put("id",chat+":new").put("role","user")
            .set("parts",json.array().add(json.object().put("type","text").put("text","Continue the migrated conversation.")))));
        var turn=chats.prepare("alice",chat,next,alice);
        var tail=chats.request(turn).path("memory_context").path("tail");
        assertThat(tail.size()).isEqualTo(1);assertThat(tail.get(0).path("id").asText()).isEqualTo(chat+":old");
        operations.cancel("alice",chat);executions.release(turn.execution());
    }
}
