package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** Normal session/CSRF/owner checks; no generation and no synthetic answer persistence. */
@RestController
class ChatContextPerformanceController {
    private final Store store;private final ChatService chats;private final Json json;private final ExecutionRegistry executions;private final BackendProperties properties;private final ChatCaches caches;
    ChatContextPerformanceController(Store store,ChatService chats,Json json,ExecutionRegistry executions,BackendProperties properties,ChatCaches caches){
        this.store=store;this.chats=chats;this.json=json;this.executions=executions;this.properties=properties;this.caches=caches;
    }
    @PostMapping("/api/performance/context") Object context(Principal actor,@RequestBody JsonNode body,HttpServletRequest request){
        if(!properties.performanceTestEnabled())throw new ApiException(404,"not_found");
        if(!body.path("weight_mode").asText("fast").equals("fast"))throw new ApiException(422,"unsupported_performance_mode");
        boolean outer=ContextTrace.active();
        if(Boolean.getBoolean("javaqa.context.diagnostics") && !outer)ContextTrace.begin();
        long controllerStart=System.nanoTime();if(outer)ContextTrace.record("http_before_controller",ContextTrace.started());
        ContextTrace.phase("controller_setup");
        String chat=Json.required(body,"chat_id",200);var row=store.owned(actor.getName(),chat);
        String execution=Json.id(),token=Json.id()+Json.id();int revision=store.number(row,"revision");
        executions.registerProbe(execution,actor.getName(),chat,revision,token,request.getSession(false));long start=System.nanoTime();
        ContextTrace.phase("context");
        try{
            executions.check(execution,token,actor.getName());
            int sequence=ContextTrace.measure("probe_next_sequence",()->store.db.queryForObject("SELECT COALESCE(MAX(seq),0)+1 FROM app_messages WHERE chat_id=?",Integer.class,chat));
            var parts=json.array().add(json.object().put("type","text").put("text","Controlled context assembly probe."));
            var turn=new ChatService.Turn(actor.getName(),chat,"probe-current","probe-assistant",sequence,revision,"fast",parts,execution,token);
            var memory=ContextTrace.measure("request_assembly",()->chats.request(turn)).path("memory_context");executions.check(execution,token,actor.getName());
            var digest=json.object();digest.set("tail",memory.path("tail"));digest.set("snapshot",memory.path("snapshot"));
            var result=json.object();result.setAll((com.fasterxml.jackson.databind.node.ObjectNode)json.node(Map.of("profile","java-chat-context-v2","weight_mode","fast","persisted",false,"generation_called",false,
                "context_sha256",ContextTrace.measure("probe_digest",()->Json.hash(json.write(digest))),"context_count",memory.path("tail").size(),"context_load_ms",(System.nanoTime()-start)/1_000_000.0)));
            if(Boolean.getBoolean("javaqa.context.diagnostics")){result.put("diagnostics_id",ContextTrace.id());result.set("diagnostics_ms",json.node(ContextTrace.snapshot()));result.set("diagnostics_jvm",json.node(ContextTrace.jvm()));}
            result.put("history_policy","qa-text-v1").put("legacy_cache_maintenance",caches.usesLegacyMaintenance());
            result.put("cache_enabled",caches.settings.contextEnabled());result.set("cache_metrics",json.node(caches.metrics()));return result;
        }finally{
            executions.release(execution);ContextTrace.record("controller_total",controllerStart);
            if(!outer)ContextTrace.clear();else{ContextTrace.phase("http_after");ContextTrace.afterController();}
        }
    }
}
