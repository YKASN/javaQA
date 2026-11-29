package com.javaqa.backend;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PlainHistoryIntegrationTest extends BackendIntegrationTest {
    @Test void oldSourcesAndAttachmentsDoNotGateTextHistoryOrLoadSnapshots() throws Exception {
        var alice=session("alice");String chat=create(alice);
        var old=json.array().add(json.object().put("type","text").put("text","Saved answer about the old file."));
        old.add(chats.part("data-evidence-provenance",fixtureProof()));
        old.add(chats.part("data-attachment",json.object().put("attachment_id","att_deleted")));
        old.add(json.object().put("type","tool-rag_search").put("output","PRIVATE SOURCE METADATA"));
        store.addMessage(chat,"old-answer","assistant",old,1);
        store.db.update("DELETE FROM app_space_grants WHERE user_id='alice'");spaces.permissionsChanged();
        // Deliberately unreadable old payload: ordinary history must never load it.
        store.db.update("INSERT INTO app_snapshots(chat_id,revision,version,payload) VALUES(?,1,1,'invalid old snapshot')",chat);
        var input=json.object();input.set("messages",json.array().add(json.object().put("id","next").put("role","user")
            .set("parts",json.array().add(json.object().put("type","text").put("text","Continue our conversation.")))));
        var turn=chats.prepare("alice",chat,input,alice);
        try {
            var context=chats.request(turn).path("memory_context");
            assertThat(context.path("authorization").asText()).isEqualTo("java-history-text-v1");
            assertThat(context.path("snapshot").isNull()).isTrue();
            assertThat(context.path("source_dependencies").isEmpty()).isTrue();
            assertThat(context.path("tail").size()).isEqualTo(2);
            assertThat(context.path("tail").get(1).path("content").asText()).isEqualTo("Saved answer about the old file.");
            assertThat(json.write(context)).doesNotContain("att_deleted","PRIVATE SOURCE METADATA","doc1");
            var forged=new ChatService.Turn("bob",chat,turn.message(),turn.assistant(),turn.sequence(),turn.revision(),turn.mode(),turn.parts(),turn.execution(),turn.token());
            assertThatThrownBy(()->chats.request(forged)).isInstanceOf(ApiException.class);
            store.db.update("UPDATE app_users SET disabled=TRUE WHERE id='alice'");
            assertThatThrownBy(()->chats.request(turn)).isInstanceOf(ApiException.class);
        } finally { executions.release(turn.execution()); }
    }
}
