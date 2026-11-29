package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class AsyncController {
    final AsyncJobs jobs;final DocumentBuilds builds;final CatalogController catalog;final AsyncSettings settings;final AsyncDelivery delivery;final AsyncIdempotency redis;
    AsyncController(AsyncJobs jobs,DocumentBuilds builds,CatalogController catalog,AsyncSettings settings,AsyncDelivery delivery,AsyncIdempotency redis){this.jobs=jobs;this.builds=builds;this.catalog=catalog;this.settings=settings;this.delivery=delivery;this.redis=redis;}
    @GetMapping("/internal/persistence/jobs/status") Object status(@RequestHeader(value="X-Catalog-Token",required=false) String token){
        catalog.authorize(token);return Map.of("kb_enabled",settings.kb,"attachment_mode","direct-tool",
            "budgets",jobs.db.queryForList("SELECT * FROM app_async_budget"),"states",jobs.db.queryForList("SELECT kind,status,COUNT(*) AS count FROM app_async_jobs GROUP BY kind,status"),
            "outbox",jobs.db.queryForList("SELECT status,COUNT(*) AS count FROM app_async_outbox GROUP BY status"),
            "oldest_pending_ms",jobs.db.queryForObject("SELECT COALESCE(MAX(?-created_at),0) FROM app_async_jobs WHERE status IN "+AsyncJobs.LIVE,Long.class,Json.now()),
            "delivery",Map.of("send_failures",delivery.sendFailures.sum(),"receive_failures",delivery.receiveFailures.sum(),"ack_failures",delivery.ackFailures.sum(),"redis_hits",redis.hits.sum(),"redis_failures",redis.failures.sum()));
    }
    @PostMapping("/internal/persistence/jobs/documents") ResponseEntity<?> submit(@RequestHeader(value="X-Catalog-Token",required=false) String token,@RequestBody JsonNode body){catalog.authorize(token);return ResponseEntity.accepted().body(builds.submit(body));}
    @GetMapping("/internal/persistence/jobs/{id}") Object job(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String id){catalog.authorize(token);return jobs.view(id);}
    @PostMapping("/internal/persistence/jobs/{id}/retry") Object retry(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String id){
        catalog.authorize(token);var old=jobs.get(id);
        if(!AsyncJobs.s(old,"kind").equals("KB")||!Set.of("FAILED","EXPIRED").contains(AsyncJobs.s(old,"status")))throw new ApiException(409,"job_not_retryable");
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)jobs.json.read(AsyncJobs.s(old,"input_payload"));
        var resource=jobs.db.queryForList("SELECT desired_seq FROM app_async_resources WHERE resource_key=?",AsyncJobs.s(old,"resource_key")).getFirst();
        if(AsyncJobs.n(resource,"desired_seq")!=AsyncJobs.n(old,"resource_seq"))throw new ApiException(409,"resource_sequence_changed");
        body.put("expected_seq",AsyncJobs.n(resource,"desired_seq")).put("idempotency_key","retry:"+Json.id()).put("retry_of",id);
        return builds.submit(body);
    }
    @GetMapping("/internal/persistence/jobs/documents/{id}/sequence") Object sequence(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String id){catalog.authorize(token);PersistenceService.id(id);var rows=jobs.db.queryForList("SELECT desired_seq FROM app_async_resources WHERE resource_key=?","kb:"+id);return Map.of("desired_seq",rows.isEmpty()?0:AsyncJobs.n(rows.getFirst(),"desired_seq"));}
    @DeleteMapping("/internal/persistence/jobs/documents/{id}") Object delete(@RequestHeader(value="X-Catalog-Token",required=false) String token,@PathVariable String id){catalog.authorize(token);builds.delete(PersistenceService.id(id));return Map.of("deactivated",true);}
    @PostMapping("/internal/async/validate") Object validate(@RequestBody JsonNode body){
        var row=jobs.get(Json.required(body,"job_id",64));
        String token=Json.required(body,"token",64);long fence=body.path("fence").asLong(-1);
        if(!Json.equal(token,AsyncJobs.s(row,"worker_token"))||fence!=AsyncJobs.n(row,"fence"))throw new ApiException(409,"stale_worker");
        var claim=new AsyncJobs.Claim(AsyncJobs.s(row,"job_id"),AsyncJobs.s(row,"kind"),AsyncJobs.s(row,"resource_key"),AsyncJobs.n(row,"resource_seq"),fence,token,AsyncJobs.n(row,"deadline_at"),jobs.json.read(AsyncJobs.s(row,"input_payload")));
        if(!jobs.valid(claim))throw new ApiException(409,"stale_worker");
        if(!claim.kind().equals("KB"))throw new ApiException(409,"document_jobs_only");
        return Map.of("valid",true,"kind",claim.kind(),"input_hash",AsyncJobs.s(row,"input_hash"),"resource_key",claim.resource(),"source_hash",claim.input().path("sha256").asText());
    }
}
