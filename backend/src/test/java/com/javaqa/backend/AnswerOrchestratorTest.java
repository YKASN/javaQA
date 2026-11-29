package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AnswerOrchestratorTest {
    final Json json=new Json(new ObjectMapper());
    final PythonClient python=mock(PythonClient.class);
    final ExecutionRegistry executions=mock(ExecutionRegistry.class);
    final ModelAdmission admission=new ModelAdmission(true,1,1,1,1000);
    final AnswerOrchestrator service=new AnswerOrchestrator(python,admission,executions);
    JsonNode request(String mode){return json.object().put("weight_mode",mode).put("session_id","chat");}
    @Test void allModesUseOneCompleteComputationAndOneLease()throws Exception{
        for(String mode:List.of("fast","thinking","auto")){
            var events=new ArrayList<String>();
            doAnswer(call->{
                assertThat(admission.snapshot()).containsEntry("active",1);
                long deadline=call.getArgument(4);
                assertThat(deadline).isBetween(System.currentTimeMillis()+170000,System.currentTimeMillis()+180000);
                ((PythonClient.EventConsumer)call.getArgument(5)).accept("done",json.object().put("status","success"));return null;
            }).when(python).chat(eq("alice"),any(),eq("exec"),eq("token"),anyLong(),any());
            service.chat("alice",request(mode),"exec","token",(name,data)->events.add(name));
            assertThat(events).containsExactly("done");
            assertThat(admission.snapshot()).containsEntry("active",0).containsEntry("tracked_users",0);
        }
        verify(python,times(3)).chat(eq("alice"),any(),eq("exec"),eq("token"),anyLong(),any());
        verify(python,never()).json(anyString(),anyString(),anyString(),any(),anyString(),anyString(),anyLong());
    }
    @Test void disabledExecutionStopsBeforeCompute(){
        doThrow(new ApiException(409,"execution_cancelled")).when(executions).check("exec","token","alice");
        assertThatThrownBy(()->service.chat("alice",request("fast"),"exec","token",(name,data)->{})).hasMessage("execution_cancelled");
        verifyNoInteractions(python);assertThat(admission.snapshot()).containsEntry("active",0);
    }
    @Test void cancellationBeforeReturnedFrameBlocksConsumerAndReleasesLease()throws Exception{
        doAnswer(call->{
            doThrow(new ApiException(409,"execution_cancelled")).when(executions).check("exec","token","alice");
            ((PythonClient.EventConsumer)call.getArgument(5)).accept("token",json.object().put("content","not released"));return null;
        }).when(python).chat(eq("alice"),any(),eq("exec"),eq("token"),anyLong(),any());
        var events=new ArrayList<String>();
        assertThatThrownBy(()->service.chat("alice",request("fast"),"exec","token",(name,data)->events.add(name))).hasMessage("execution_cancelled");
        assertThat(events).isEmpty();assertThat(admission.snapshot()).containsEntry("active",0);
    }
}
