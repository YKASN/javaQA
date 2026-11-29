package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** Server-to-server callbacks. The security filter requires a separate backend token. */
@RestController
@RequestMapping("/internal/python")
class InternalController {
    private final Store store;private final Json json;private final AttachmentService files;private final ExecutionRegistry executions;private final SpaceAccess spaces;
    InternalController(Store store,Json json,AttachmentService files,ExecutionRegistry executions,SpaceAccess spaces){this.store=store;this.json=json;this.files=files;this.executions=executions;this.spaces=spaces;}
    @PostMapping("/access") Object access(@RequestBody JsonNode body,
            @RequestHeader(value="X-Backend-Execution-ID",required=false) String execution,
            @RequestHeader(value="X-Backend-Execution-Token",required=false) String token){
        String actor=Json.required(body,"user_id",200);var user=store.user(actor);
        if(execution!=null || token!=null)executions.check(execution,token,actor);
        return spaces.access(actor,body);
    }
    @PostMapping("/access/search-scope") Object searchScope(@RequestBody JsonNode body,
            @RequestHeader(value="X-Backend-Execution-ID",required=false) String execution,
            @RequestHeader(value="X-Backend-Execution-Token",required=false) String token){
        String actor=Json.required(body,"user_id",200);store.user(actor);
        if(execution!=null || token!=null)executions.check(execution,token,actor);
        return spaces.searchScope(actor,body);
    }
    @GetMapping("/attachments/{id}") Object attachment(@PathVariable String id,@RequestParam("user_id") String actor,@RequestParam("chat_id") String chat,jakarta.servlet.http.HttpServletRequest request){
        String execution=request.getHeader("X-Backend-Execution-ID"), token=request.getHeader("X-Backend-Execution-Token");
        if(execution!=null || token!=null)executions.check(execution,token,actor);
        var row=files.authorized(actor,chat,id);var result=files.view(row);result.set("items",json.read(store.str(row,"evidence")));return result;
    }
    @GetMapping("/attachments/{id}/content") ResponseEntity<byte[]> original(@PathVariable String id,@RequestParam("user_id") String actor,@RequestParam("chat_id") String chat,jakarta.servlet.http.HttpServletRequest request){
        String execution=request.getHeader("X-Backend-Execution-ID"), token=request.getHeader("X-Backend-Execution-Token");
        if(execution!=null || token!=null)executions.check(execution,token,actor);
        var row=files.authorized(actor,chat,id);return ResponseEntity.ok().contentType(MediaType.parseMediaType(store.str(row,"mime_type"))).header("Cache-Control","no-store").body(files.content(row));
    }
}
