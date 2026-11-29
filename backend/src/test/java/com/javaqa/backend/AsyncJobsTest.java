package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:async-jobs;DB_CLOSE_DELAY=-1",
    "javaqa.async.kb-enabled=true","javaqa.async.compute-token=async-compute-fixture-0123456789abcdef",
    "javaqa.async.max-pending=3","javaqa.async.per-owner=2","javaqa.async.max-bytes=100000",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s="})
class AsyncJobsTest {
    @Autowired AsyncJobs jobs;@Autowired DocumentBuilds builds;@Autowired AttachmentService files;
    @Autowired Store store;@Autowired Json json;@Autowired PersistenceService data;@Autowired SpaceAccess spaces;@Autowired PersistenceMapper persistenceMapper;
    @Autowired AsyncDelivery delivery;
    @MockitoBean VectorPersistence vectors;@MockitoBean AsyncComputeClient compute;
    @BeforeEach void reset(){
        org.mockito.Mockito.reset(vectors,compute);
        for(String table:List.of("app_async_attempts","app_async_outbox","app_async_jobs","app_async_resources","app_kb_builds","app_kb_chunks","app_kb_documents","app_revisions","app_attachment_blobs","app_attachments","app_batches"))store.db.update("DELETE FROM "+table);
        store.db.update("UPDATE app_async_budget SET pending_count=0,pending_bytes=0");
        store.db.update("DELETE FROM app_space_grants WHERE user_id='async-user'");store.db.update("DELETE FROM app_users WHERE id='async-user'");
        store.db.update("INSERT INTO app_users(id,username,name,email) VALUES('async-user','async-user','Async','async@example.invalid')");
        store.db.update("DELETE FROM app_document_sources WHERE doc_id='async-doc'");
        store.db.update("INSERT INTO app_document_sources(doc_id,site,space_id,active,source_version,content_hash,sync_token,updated_at) VALUES('async-doc','example.atlassian.net','1867781',TRUE,'1',?,'baseline',0)","a".repeat(64));
        store.db.update("INSERT INTO app_space_grants(user_id,site,space_id,can_read,updated_at) VALUES('async-user','example.atlassian.net','1867781',TRUE,0)");spaces.permissionsChanged();
    }
    ObjectNode input(String key){return (ObjectNode)json.read("""
        {"document":{"doc_id":"async-doc","content":"Original content","title":"Async contract","chunks":[{"chunk_id":"chunk-1","text":"Original content","index":0}],"sections":[]},"source":{"doc_id":"async-doc","site":"example.atlassian.net","space_id":"1867781","source_version":"2","content_hash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},"expected_seq":0,"idempotency_key":"KEY"}
        """.replace("KEY",key));}
    ObjectNode result(){var r=json.object();r.set("document",input("x").path("document"));
        r.set("lexical_rows",json.array().add(json.object().put("doc_id","async-doc").put("chunk_id","chunk-1").put("chunk_index",0).put("text","Original content")));
        r.set("evidence",json.array().add(json.object().put("doc_id","async-doc").put("chunk_id","chunk-1").put("chunk_index",0).set("embedding",json.node(List.of(1.0,0.0)))));r.set("sections",json.array());return r;}
    String submit(String key){return ((Map<?,?>)builds.submit(input(key))).get("job_id").toString();}
    AsyncJobs.Claim claim(String id){return jobs.claim(id,AsyncJobs.s(jobs.get(id),"input_hash"));}
    @Test void duplicateDeliveriesAndCrashAfterCommitPublishOnlyOnce()throws Exception{
        String id=submit("once");assertThat(submit("once")).isEqualTo(id);
        var winners=new CopyOnWriteArrayList<AsyncJobs.Claim>();
        try(var pool=Executors.newFixedThreadPool(8)){
            var work=new ArrayList<Future<?>>();for(int i=0;i<100;i++)work.add(pool.submit(()->{var c=claim(id);if(c!=null)winners.add(c);}));for(var f:work)f.get();
        }
        assertThat(winners).hasSize(1);var c=winners.getFirst();var counter=new AtomicInteger();
        assertThat(jobs.complete(c,counter::incrementAndGet,json.object())).isTrue();
        assertThat(jobs.complete(c,counter::incrementAndGet,json.object())).isFalse();assertThat(claim(id)).isNull();
        assertThat(counter.get()).isEqualTo(1);assertThat(jobs.db.queryForObject("SELECT pending_count FROM app_async_budget WHERE kind='KB'",Long.class)).isZero();
    }
    @Test void staleLeaseCannotPublishAfterAnotherWorkerClaims(){
        String id=submit("lease");var old=claim(id);jobs.db.update("UPDATE app_async_jobs SET lease_until=0 WHERE job_id=?",id);
        var newer=claim(id);assertThat(newer.fence()).isGreaterThan(old.fence());
        assertThat(jobs.complete(old,()->{throw new AssertionError();},json.object())).isFalse();
        assertThat(jobs.complete(newer,()->{},json.object())).isTrue();
    }
    @Test void outboxRecoversLostSendAndAckAndDoesNotAcceptOldSender(){
        String id=submit("outbox");jobs.db.update("UPDATE app_async_outbox SET status='SENT',sent_at=0 WHERE job_id=?",id);jobs.reconcile();
        assertThat(jobs.db.queryForObject("SELECT status FROM app_async_outbox WHERE job_id=?",String.class,id)).isEqualTo("PENDING");
        jobs.db.update("UPDATE app_async_outbox SET status='SENDING',worker_token='new',lease_until=? WHERE job_id=?",Json.now()+10000,id);
        assertThat(delivery.finishSend(id,"old",true,1)).isZero();assertThat(delivery.finishSend(id,"new",true,1)).isEqualTo(1);
    }
    @Test void resourceSequenceDeletionAndIdempotencyConflictsAreEnforced(){
        String id=submit("old");var old=claim(id);var newer=input("new").put("expected_seq",1);builds.submit(newer);
        assertThat(jobs.view(id)).containsEntry("status","SUPERSEDED");assertThat(jobs.complete(old,()->{throw new AssertionError();},json.object())).isFalse();
        assertThatThrownBy(()->builds.submit(input("late"))).hasMessage("resource_sequence_changed");
        var conflict=input("old");((ObjectNode)conflict.path("document")).put("content","different");assertThatThrownBy(()->builds.submit(conflict)).hasMessage("job_idempotency_conflict");
        builds.delete("async-doc");assertThat(jobs.db.queryForObject("SELECT pending_count FROM app_async_budget WHERE kind='KB'",Long.class)).isZero();
    }
    @Test void boundedBudgetsAndAbsoluteExpiryReleaseExactlyOnce(){
        for(int i=0;i<3;i++)jobs.submit("KB","kb:budget-"+i,"",json.object(),1,Json.hash("b"+i),0);
        assertThatThrownBy(()->jobs.submit("KB","kb:overflow","",json.object(),1,Json.hash("overflow"),0)).hasMessage("async_backlog_full");
        jobs.db.update("UPDATE app_async_jobs SET deadline_at=0");jobs.reconcile();jobs.reconcile();
        assertThat(jobs.db.queryForObject("SELECT pending_count FROM app_async_budget WHERE kind='KB'",Long.class)).isZero();
    }
    @Test void partialVectorWriteKeepsOldDocumentAndNewBuildIsInvisibleUntilCommit(){
        var baseline=result();ObjectNode save=json.object();save.set("document",baseline.path("document"));save.set("lexical_rows",baseline.path("lexical_rows"));data.save(save);
        String id=submit("partial");var c=claim(id);var result=result();
        ((ArrayNode)result.path("sections")).add(json.object().put("doc_id","async-doc").put("chunk_id","section-1").set("embedding",json.node(List.of(1.0,0.0))));
        when(vectors.upsertBuild(eq("sections"),any(),eq(c.build()))).thenThrow(new ApiException(503,"section_write_failed"));
        assertThatThrownBy(()->builds.stage(c,result)).hasMessage("section_write_failed");
        assertThat(builds.physical(List.of("async-doc"),json.object())).containsExactly("async-doc");
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_kb_builds WHERE published=TRUE",Long.class)).isZero();
        assertThat(jobs.view(id)).containsEntry("status","RUNNING");
    }
    @Test void publicationArchivesOldSnapshotAndFiltersBeforeVectorTopK(){
        var baseline=result();ObjectNode save=json.object();save.set("document",baseline.path("document"));save.set("lexical_rows",baseline.path("lexical_rows"));data.save(save);
        var request=input("publish");((ObjectNode)request.path("document")).put("content","New complete content");
        String id=((Map<?,?>)builds.submit(request)).get("job_id").toString();var c=claim(id);var result=result();((ObjectNode)result.path("document")).put("content","New complete content");
        builds.stage(c,result);assertThat(builds.physical(List.of("async-doc"),json.object())).containsExactly("async-doc");
        assertThat(jobs.complete(c,()->builds.publish(c,result),json.object())).isTrue();
        assertThat(builds.physical(List.of("async-doc"),json.object())).containsExactly(c.build());
        assertThat(json.read(store.str(builds.selected("async-doc","async-doc"),"payload")).path("content").asText()).isEqualTo("Original content");
        assertThatThrownBy(()->builds.physical(List.of("async-doc"),json.object().put("async-doc","bld_unpublished"))).hasMessage("publication_snapshot_unavailable");
        store.db.update("UPDATE app_document_sources SET space_id='99',active=TRUE WHERE doc_id='async-doc'");
        builds.submit(request);assertThat(store.db.queryForObject("SELECT active FROM app_document_sources WHERE doc_id='async-doc'",Boolean.class)).isTrue();
    }
    @Test void publicationAdvancesCorpusAndDirectoryVersionsWithoutChangingGrantsOrHistory(){
        // Async publication must invalidate both shared BM25 and metadata caches, independently of user grants.
        var grants=spaces.readableSpaces("async-user");
        long corpus=persistenceMapper.revision();
        long catalog=store.db.queryForObject("SELECT catalog_version FROM app_chat_cache_state WHERE id=1",Long.class);
        long history=store.db.queryForObject("SELECT COUNT(*) FROM app_chat_events",Long.class);
        String id=submit("cross-feature");var c=claim(id);var result=result();
        builds.stage(c,result);
        assertThat(persistenceMapper.revision()).isEqualTo(corpus); // Staged vectors are not a publication.
        assertThat(jobs.complete(c,()->builds.publish(c,result),json.object())).isTrue();
        assertThat(persistenceMapper.revision()).isGreaterThan(corpus);
        assertThat(store.db.queryForObject("SELECT catalog_version FROM app_chat_cache_state WHERE id=1",Long.class)).isGreaterThan(catalog);
        assertThat(spaces.readableSpaces("async-user")).isEqualTo(grants);
        assertThat(store.db.queryForObject("SELECT COUNT(*) FROM app_chat_events",Long.class)).isEqualTo(history);
        assertThat(claim(id)).isNull();
    }
}
