package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Read-only business workflow. Simulator output is never saved as Chat/Memory. */
@Service
class PerformanceOrchestrator {
    private final PythonClient python;private final QuestionCacheService cache;private final SimulatorClient simulator;
    private final EvidenceAuthorization evidence;private final ModelAdmission admission;private final ExecutionRegistry executions;
    private final Json json;private final boolean preparationOnly;
    PerformanceOrchestrator(PythonClient python,QuestionCacheService cache,SimulatorClient simulator,EvidenceAuthorization evidence,
        ModelAdmission admission,ExecutionRegistry executions,Json json,@Value("${javaqa.performance-preparation-only:false}") boolean preparationOnly){
        this.python=python;this.cache=cache;this.simulator=simulator;this.evidence=evidence;this.admission=admission;
        this.executions=executions;this.json=json;this.preparationOnly=preparationOnly;
    }
    ObjectNode run(String actor,String chat,String query,int topK,String requestId,String execution,String token){
        long started=System.nanoTime(),deadline=System.currentTimeMillis()+180000;
        executions.bindDeadline(execution,deadline);
        executions.bindMode(execution,"fast");
        try(var lease=admission.acquire(actor,()->check(actor,execution,token,deadline))){
            check(actor,execution,token,deadline);
            JsonNode hit=cache.lookup(actor,query,topK,preparationOnly,deadline);
            check(actor,execution,token,deadline);
            var payload=json.object().put("user_id",actor).put("chat_id",chat).put("query",query).put("top_k",topK)
                .put("request_id",requestId).put("weight_mode","fast").put("preparation_only",preparationOnly);
            if(hit!=null)payload.set("provided_evidence",hit);
            long rpcStart=System.nanoTime();
            JsonNode computed;boolean cacheInvalidated=false;
            try{computed=python.json("POST","/api/internal/performance/retrieve",actor,payload,execution,token,deadline);}
            catch(ApiException rejected){
                if(hit==null || !java.util.List.of(403,404,409,410,422).contains(rejected.status))throw rejected;
                // A stale/malformed cached compute input is a miss. Live retrieval still performs all current checks.
                check(actor,execution,token,deadline);payload.remove("provided_evidence");hit=null;cacheInvalidated=true;
                computed=python.json("POST","/api/internal/performance/retrieve",actor,payload,execution,token,deadline);
            }
            long rpcEnd=System.nanoTime();
            check(actor,execution,token,deadline);
            JsonNode top=computed.path("evidence");String status=computed.path("status").asText();
            if(!SpaceAccess.POLICY.equals(computed.path("access_policy").asText()) || !"fast".equals(computed.path("weight_mode").asText())
                || !"performance-compute-v2".equals(computed.path("profile").asText())
                || !computed.path("generation_called").isBoolean() || computed.path("generation_called").booleanValue()
                || !computed.path("timings").path("python_compute_ms").isNumber()
                || !Double.isFinite(computed.path("timings").path("python_compute_ms").asDouble())
                || computed.path("timings").path("python_compute_ms").asDouble()<0
                || !requestId.equals(computed.path("request_id").asText()) || !top.isArray() || top.size()>topK
                || !computed.path("top_k_sha256").asText().matches("[a-f0-9]{64}")
                || computed.path("top_k_count").asInt(-1)!=top.size()
                || !("success".equals(status) && !top.isEmpty() || "no_context".equals(status) && top.isEmpty()))
                throw new ApiException(502,"performance_compute_contract_invalid");
            evidence.verifyProvenance(actor,chat,computed.path("evidence_provenance"));
            long prepared=System.nanoTime();
            ObjectNode result=json.object().put("profile","performance-only").put("timing_contract","java-business-v2")
                .put("simulated",true).put("persisted",false).put("status",status).put("weight_mode","fast")
                .put("access_policy",SpaceAccess.POLICY).put("request_id",requestId).put("top_k_count",top.size())
                .put("top_k_sha256",computed.path("top_k_sha256").asText()).put("cache_hit",hit!=null).put("cache_invalidated",cacheInvalidated).put("generation_called",false);
            result.set("observation",computed.path("observation"));
            double generationMs=0;
            if(!top.isEmpty() && !preparationOnly){
                check(actor,execution,token,deadline);
                var generated=simulator.generate(requestId,query,top,computed.path("top_k_sha256").asText(),deadline,actor,execution,token);
                generationMs=(System.nanoTime()-prepared)/1_000_000.0;
                result.put("generation_called",true).put("delay_actual_ms",generated.path("delay_actual_ms").asDouble())
                    .put("delay_target_ms",generated.path("delay_target_ms").asDouble());
                // Deliberately do not copy the synthetic answer into business storage or this result.
            }else if(!top.isEmpty()){
                if(!"generation_payload_ready".equals(computed.path("test_boundary").asText())
                    || !computed.path("payload_bytes").isIntegralNumber() || computed.path("payload_bytes").asLong()<=0
                    || !computed.path("payload_sha256").asText().matches("[a-f0-9]{64}"))
                    throw new ApiException(502,"performance_payload_contract_invalid");
                result.put("test_boundary","generation_payload_ready").put("payload_bytes",computed.path("payload_bytes").asLong())
                    .put("payload_sha256",computed.path("payload_sha256").asText()).put("delay_actual_ms",0).put("delay_target_ms",0);
            }
            long release=System.nanoTime();
            check(actor,execution,token,deadline);
            evidence.verifyProvenance(actor,chat,computed.path("evidence_provenance"));
            if(hit==null && !top.isEmpty())cache.put(actor,query,top,topK,preparationOnly);
            check(actor,execution,token,deadline);
            var timings=json.object().put("java_admission_wait_ms",lease.waitedMs()).put("java_python_rpc_ms",(rpcEnd-rpcStart)/1_000_000.0)
                .put("java_remote_call_ms",(rpcEnd-rpcStart)/1_000_000.0)
                .put("java_before_rpc_ms",(rpcStart-started)/1_000_000.0).put("java_after_rpc_ms",(System.nanoTime()-rpcEnd)/1_000_000.0)
                .put("retrieval_with_access_ms",(prepared-started)/1_000_000.0).put("generation_roundtrip_ms",generationMs)
                .put("release_access_ms",(System.nanoTime()-release)/1_000_000.0).put("java_controller_ms",(System.nanoTime()-started)/1_000_000.0)
                .put("python_compute_ms",computed.path("timings").path("python_compute_ms").asDouble());
            result.set("timings",timings);return result;
        }
    }
    private void check(String actor,String execution,String token,long deadline){
        if(System.currentTimeMillis()>=deadline)throw new ApiException(504,"request_deadline_exceeded");
        executions.check(execution,token,actor);
    }
}
