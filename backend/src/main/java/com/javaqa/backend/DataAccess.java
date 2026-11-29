package com.javaqa.backend;

import org.springframework.stereotype.Component;
import org.springframework.web.context.request.*;

/** Preserve enabled-actor and request execution cancellation checks on storage RPCs. */
@Component
class DataAccess {
    final Store store;final ExecutionRegistry executions;
    DataAccess(Store store,ExecutionRegistry executions){this.store=store;this.executions=executions;}
    void check(String actor){
        store.user(actor);
        if(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes){
            var request=attributes.getRequest();String execution=request.getHeader("X-Backend-Execution-ID"),token=request.getHeader("X-Backend-Execution-Token");
            if(execution!=null || token!=null)executions.check(execution,token,actor);
            String header=request.getHeader("X-User-ID");if(header!=null && !actor.equals(header))throw new ApiException(403,"actor_binding_mismatch");
        }
    }
}
