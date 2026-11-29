package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import org.springframework.stereotype.Service;

/** Java owns one admission/deadline; Python performs one complete computation. */
@Service
class AnswerOrchestrator {
    private final PythonClient python;
    private final ModelAdmission admission;
    private final ExecutionRegistry executions;
    AnswerOrchestrator(PythonClient python,ModelAdmission admission,ExecutionRegistry executions){
        this.python=python;this.admission=admission;this.executions=executions;
    }
    void chat(String actor,JsonNode request,String execution,String token,PythonClient.EventConsumer consumer)throws IOException{
        long deadline=System.currentTimeMillis()+180000;
        executions.bindDeadline(execution,deadline);
        executions.bindMode(execution,request.path("weight_mode").asText("fast"));
        try(var lease=admission.acquire(actor,()->check(actor,execution,token,deadline))){
            check(actor,execution,token,deadline);
            python.chat(actor,request,execution,token,deadline,(name,data)->{
                check(actor,execution,token,deadline);
                consumer.accept(name,data);
            });
            check(actor,execution,token,deadline);
        }
    }
    private void check(String actor,String execution,String token,long deadline){
        if(System.currentTimeMillis()>=deadline)throw new ApiException(504,"request_deadline_exceeded");
        executions.check(execution,token,actor);
    }
}
