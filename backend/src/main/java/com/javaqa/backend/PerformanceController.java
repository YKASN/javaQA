package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** Read-only benchmark path. Synthetic answers never enter normal chats or Memory. */
@RestController
class PerformanceController {
    private final Store store;
    private final ExecutionRegistry executions; private final BackendProperties properties;
    private final PerformanceOrchestrator workflow;
    PerformanceController(Store store,ExecutionRegistry executions,BackendProperties properties,PerformanceOrchestrator workflow){
        this.store=store;this.executions=executions;this.properties=properties;
        this.workflow=workflow;
        if(properties.performanceTestEnabled() && !List.of("127.0.0.1","localhost","::1").contains(properties.bindHost()))
            throw new IllegalStateException("performance_profile_requires_loopback_bind");
    }
    @PostMapping("/api/performance/ask")
    Object ask(Principal actor,@RequestBody JsonNode body,HttpServletRequest request){
        if(!properties.performanceTestEnabled())throw new ApiException(404,"not_found");
        String chat=Json.required(body,"chat_id",200),query=Json.required(body,"query",16000);
        String mode=Json.text(body,"weight_mode","fast");
        if(!"fast".equals(mode))throw new ApiException(422,"unsupported_performance_mode");
        int topK=body.path("top_k").asInt(5);
        if(body.has("top_k") && (!body.path("top_k").isIntegralNumber() || !body.path("top_k").canConvertToInt()) || topK<1 || topK>20)
            throw new ApiException(422,"invalid_top_k");
        var row=store.owned(actor.getName(),chat);
        String execution=Json.id(),token=Json.id()+Json.id(),requestId=Json.id();
        executions.registerProbe(execution,actor.getName(),chat,store.number(row,"revision"),token,request.getSession(false));
        try{
            return workflow.run(actor.getName(),chat,query,topK,requestId,execution,token);
        }finally{executions.release(execution);}
    }
}
