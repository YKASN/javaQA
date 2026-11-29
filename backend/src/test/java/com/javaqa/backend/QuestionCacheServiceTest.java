package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class QuestionCacheServiceTest {
    final Json json=new Json(new ObjectMapper());
    final QuestionTopKCache cache=mock(QuestionTopKCache.class);
    final SimulatorClient simulator=mock(SimulatorClient.class);
    final String id="a".repeat(64);
    final QuestionCacheService service=new QuestionCacheService(cache,simulator,json,true,true,"test-epoch");
    JsonNode entry(){
        var e=json.object().put("schema","space-id-v2").put("id",id).put("question","When is review due?");
        e.set("top5",json.array().add(json.object().put("doc_id","doc1").put("chunk_id","chunk1").put("title","Review").put("content","Friday")
            .put("retrieval_query","When is review due?").put("retrieval_mode","hybrid").put("score",1).put("source_type","knowledge").put("source_version",1).put("content_hash","c".repeat(64))));return e;
    }
    void listing(){
        var list=json.object();list.set("entries",json.array().add(json.object().put("id",id)));list.set("allowed_spaces",json.array());
        when(cache.list(eq("alice"),anyString())).thenReturn(list);
        when(simulator.select(anyString(),any(),anyLong())).thenReturn(id);
    }
    @Test void selectionAlwaysUsesFreshAuthorizedGet(){
        listing();var result=json.object().put("authority","java").put("authorized",true);result.set("entry",entry());
        when(cache.get(eq("alice"),anyString(),eq(id))).thenReturn(result);
        assertThat(service.lookup("alice","When is review due?",5,false,Long.MAX_VALUE)).isNotNull();
        var order=inOrder(cache,simulator);order.verify(cache).list(eq("alice"),anyString());order.verify(simulator).select(anyString(),any(),anyLong());order.verify(cache).get(eq("alice"),anyString(),eq(id));
        when(cache.get(eq("alice"),anyString(),eq(id))).thenReturn(json.object().put("authority","java").put("authorized",false));
        assertThat(service.lookup("alice","When is review due?",5,false,Long.MAX_VALUE)).isNull();
    }
    @Test void preparationAndDifferentTopKDoNotTouchCache(){
        assertThat(service.lookup("alice","Question",5,true,Long.MAX_VALUE)).isNull();
        assertThat(service.lookup("alice","Question",2,false,Long.MAX_VALUE)).isNull();
        service.put("alice","Question",entry().path("top5"),5,true);
        verifyNoInteractions(cache,simulator);
    }
    @Test void malformedSerializedEvidenceIsAMiss(){
        listing();var malformed=(com.fasterxml.jackson.databind.node.ObjectNode)entry();
        ((com.fasterxml.jackson.databind.node.ObjectNode)malformed.path("top5").get(0)).remove("content");
        var result=json.object().put("authority","java").put("authorized",true);result.set("entry",malformed);
        when(cache.get(eq("alice"),anyString(),eq(id))).thenReturn(result);
        assertThat(service.lookup("alice","Question",5,false,Long.MAX_VALUE)).isNull();
    }
}
