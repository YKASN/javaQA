package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:attachment-direct;DB_CLOSE_DELAY=-1",
    "javaqa.async.kb-enabled=true","javaqa.async.compute-token=direct-fixture-0123456789abcdef0123456789",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s="})
class AttachmentDirectTest {
    @Autowired AttachmentService files;@Autowired Store store;@Autowired Json json;@Autowired AsyncJobs jobs;
    @MockitoBean PythonClient python;
    @BeforeEach void setup(){
        reset(python);
        for(String table:List.of("app_revisions","app_attachment_blobs","app_attachments","app_batches"))store.db.update("DELETE FROM "+table);
        store.db.update("DELETE FROM app_users WHERE id='direct-user'");
        store.db.update("INSERT INTO app_users(id,username,name,email) VALUES('direct-user','direct-user','Direct','direct@example.invalid')");
        when(python.parse(anyString(),anyString(),anyString(),any())).thenAnswer(i->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return parsed("Extracted plain text");
        });
    }
    JsonNode parsed(String text){return json.object().set("items",json.array().add(json.object().put("evidence_id","e1").put("content",text).put("confidence",1.0)));}
    ObjectNode upload(){String batch=files.batch("direct-user",json.object()).path("id").asText();return files.upload("direct-user",batch,"notes.txt","text/plain","Original text".getBytes());}
    JsonNode evidence(String id){return json.read(store.str(files.owned("direct-user",id),"evidence"));}
    @Test void directUploadAndRetryNeverCreateJobsAndRunOutsideTransactions(){
        long tasks=store.db.queryForObject("SELECT COUNT(*) FROM app_async_jobs",Long.class);
        long events=store.db.queryForObject("SELECT COUNT(*) FROM app_async_outbox",Long.class);
        long resources=store.db.queryForObject("SELECT COUNT(*) FROM app_async_resources",Long.class);
        var result=upload();String id=result.path("id").asText();
        assertThat(result.path("status").asText()).isEqualTo("ready");assertThat(result.has("job_id")).isFalse();
        assertThat(files.content(files.owned("direct-user",id))).isEqualTo("Original text".getBytes());
        files.retry("direct-user",id);
        assertThat(files.owned("direct-user",id)).containsEntry("evidence_version",2);
        assertThat(evidence(id).get(0).path("content").asText()).isEqualTo("Extracted plain text");
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_async_jobs",Long.class)).isEqualTo(tasks);
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_async_outbox",Long.class)).isEqualTo(events);
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_async_resources",Long.class)).isEqualTo(resources);
        verify(python,times(2)).parse(eq(id),eq("notes.txt"),eq("text/plain"),any());
        assertThatThrownBy(()->jobs.submit("ATTACHMENT","att:forbidden","direct-user",json.object(),1,"x",0)).hasMessage("document_jobs_only");
    }
    @Test void deleteDuringToolCallPreventsLatePublication(){
        when(python.parse(anyString(),anyString(),anyString(),any())).thenAnswer(i->{files.remove("direct-user",i.getArgument(0));return parsed("late");});
        assertThatThrownBy(this::upload).hasMessage("resource_not_found");
        assertThat(store.db.queryForObject("SELECT evidence FROM app_attachments",String.class)).isEqualTo("[]");
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_attachment_blobs",Long.class)).isZero();
    }
    @Test void retryDuringToolCallPreventsOlderResultOverwritingNewerVersion(){
        AtomicInteger calls=new AtomicInteger();
        when(python.parse(anyString(),anyString(),anyString(),any())).thenAnswer(i->{
            if(calls.incrementAndGet()==1){files.retry("direct-user",i.getArgument(0));return parsed("old");}
            return parsed("new");
        });
        var result=upload();assertThat(result.path("evidence_version").asInt()).isEqualTo(2);
        assertThat(evidence(result.path("id").asText()).get(0).path("content").asText()).isEqualTo("new");
    }
    @Test void correctionDuringRetryCannotBeOverwritten(){
        String id=upload().path("id").asText();
        when(python.parse(anyString(),anyString(),anyString(),any())).thenAnswer(i->{
            files.correct("direct-user",id,"e1",json.object().put("expected_version",2).put("corrected_content","Human edit"));return parsed("late");
        });
        files.retry("direct-user",id);
        assertThat(evidence(id).get(0).path("content").asText()).isEqualTo("Human edit");
        assertThat(files.owned("direct-user",id)).containsEntry("evidence_version",3);
    }
    @Test void expiredOrDisabledOwnerCannotPublish(){
        when(python.parse(anyString(),anyString(),anyString(),any())).thenAnswer(i->{store.db.update("UPDATE app_attachments SET expires_at=0 WHERE id=?",(String)i.getArgument(0));return parsed("late");});
        assertThatThrownBy(this::upload).hasMessage("attachment_expired");
        assertThat(store.db.queryForObject("SELECT evidence FROM app_attachments",String.class)).isEqualTo("[]");
        when(python.parse(anyString(),anyString(),anyString(),any())).thenAnswer(i->{store.db.update("UPDATE app_users SET disabled=TRUE WHERE id='direct-user'");return parsed("late");});
        assertThatThrownBy(this::upload).hasMessage("actor_disabled");
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_attachments WHERE evidence<>'[]'",Long.class)).isZero();
    }
    @Test void parserFailureIsVisibleAndCanBeRetried(){
        when(python.parse(anyString(),anyString(),anyString(),any())).thenThrow(new ApiException(503,"parser_unavailable"));
        var result=upload();assertThat(result.path("status").asText()).isEqualTo("failed");
        doReturn(parsed("recovered")).when(python).parse(anyString(),anyString(),anyString(),any());
        files.retry("direct-user",result.path("id").asText());
        assertThat(evidence(result.path("id").asText()).get(0).path("content").asText()).isEqualTo("recovered");
    }
    @Test void busyParserRejectsBeforeStoringAnUpload(){
        java.util.concurrent.Semaphore slots=((AttachmentService)org.springframework.test.util.AopTestUtils.getTargetObject(files)).parsers;
        assertThat(slots.tryAcquire(2)).isTrue();
        try{assertThatThrownBy(this::upload).hasMessage("parser_capacity_exhausted");assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_attachments",Long.class)).isZero();}
        finally{slots.release(2);}
        assertThat(upload().path("status").asText()).isEqualTo("ready");
    }
    @Test void largeExtractedTextIsNotTruncated(){
        String text="A".repeat(17*1024*1024);
        when(python.parse(anyString(),anyString(),anyString(),any())).thenReturn(parsed(text));
        String id=upload().path("id").asText();
        assertThat(evidence(id).get(0).path("content_hash").asText()).isEqualTo(Json.hash(text));
        assertThat(evidence(id).get(0).path("content").asText()).hasSize(text.length());
    }
}
