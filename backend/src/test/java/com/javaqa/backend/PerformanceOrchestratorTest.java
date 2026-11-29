package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PerformanceOrchestratorTest {
    final Json json=new Json(new ObjectMapper());final PythonClient python=mock(PythonClient.class);
    final QuestionCacheService cache=mock(QuestionCacheService.class);final SimulatorClient simulator=mock(SimulatorClient.class);
    final EvidenceAuthorization evidence=mock(EvidenceAuthorization.class);final ExecutionRegistry executions=mock(ExecutionRegistry.class);
    final ModelAdmission admission=new ModelAdmission(true,1,1,1,1000);
    final PerformanceOrchestrator service=new PerformanceOrchestrator(python,cache,simulator,evidence,admission,executions,json,false);
    JsonNode computed(){
        var result=json.object().put("profile","performance-compute-v2").put("generation_called",false).put("status","success")
            .put("access_policy","confluence_space_local").put("weight_mode","fast").put("request_id","r").put("top_k_count",1).put("top_k_sha256","a".repeat(64));
        result.set("evidence",json.array().add(json.object().put("doc_id","doc1")));result.set("evidence_provenance",json.object());
        result.set("observation",json.object());result.set("timings",json.object().put("python_compute_ms",1));return result;
    }
    void normal(){
        when(python.json(eq("POST"),eq("/api/internal/performance/retrieve"),eq("alice"),any(),eq("exec"),eq("token"),anyLong())).thenReturn(computed());
        when(simulator.generate(eq("r"),eq("Question"),any(),anyString(),anyLong(),eq("alice"),eq("exec"),eq("token")))
            .thenReturn(json.object().put("delay_actual_ms",3500).put("delay_target_ms",3500).put("answer","Synthetic answer"));
    }
    @Test void simulatorOutputIsNotAnAnswerRecordAndOneLeaseCoversWorkflow(){
        normal();var result=service.run("alice","chat","Question",5,"r","exec","token");
        assertThat(result.has("answer")).isFalse();assertThat(result.path("persisted").booleanValue()).isFalse();
        assertThat(result.path("timing_contract").asText()).isEqualTo("java-business-v2");
        verify(evidence,times(2)).verifyProvenance(eq("alice"),eq("chat"),any());
        assertThat(admission.snapshot()).containsEntry("active",0).containsEntry("tracked_users",0);
    }
    @Test void revokedDuringSimulatorWaitIsNotReleasedOrCached(){
        normal();when(simulator.generate(anyString(),anyString(),any(),anyString(),anyLong(),anyString(),anyString(),anyString())).thenAnswer(call->{
            doThrow(new ApiException(404,"source_not_found")).when(evidence).verifyProvenance(anyString(),anyString(),any());
            return json.object().put("delay_actual_ms",3500).put("delay_target_ms",3500);
        });
        assertThatThrownBy(()->service.run("alice","chat","Question",5,"r","exec","token")).hasMessage("source_not_found");
        verify(cache,never()).put(anyString(),anyString(),any(),anyInt(),anyBoolean());
        assertThat(admission.snapshot()).containsEntry("active",0);
    }
    @Test void invalidCachedComputeInputRetriesLiveRetrievalWithCurrentChecks(){
        normal();when(cache.lookup(eq("alice"),anyString(),eq(5),eq(false),anyLong())).thenReturn(json.array());
        when(python.json(eq("POST"),eq("/api/internal/performance/retrieve"),eq("alice"),any(),eq("exec"),eq("token"),anyLong()))
            .thenThrow(new ApiException(422,"python_request_rejected")).thenReturn(computed());
        var result=service.run("alice","chat","Question",5,"r","exec","token");
        assertThat(result.path("cache_invalidated").booleanValue()).isTrue();
        assertThat(result.path("cache_hit").booleanValue()).isFalse();
        verify(python,times(2)).json(eq("POST"),eq("/api/internal/performance/retrieve"),eq("alice"),any(),eq("exec"),eq("token"),anyLong());
    }
}
