package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class SimulatorClientTest {
    final Json json=new Json(new ObjectMapper());
    BackendProperties properties(boolean enabled){return new BackendProperties("","","","","",false,true,"127.0.0.1","","",enabled);}
    @Test void onlyExplicitLoopbackPerformanceDestinationsAreAllowed(){
        for(String destination:java.util.List.of("https://external.invalid","http://127.0.0.1:8011/path","http://user@127.0.0.1:8011","http://127.0.0.1:8011#fragment")){
            var service=new SimulatorClient(json,properties(true),destination,"s".repeat(32));
            assertThatThrownBy(()->service.generate("r","Question",json.array(),"a".repeat(64),Long.MAX_VALUE)).hasMessage("invalid_performance_simulator_configuration");
        }
    }
    @Test void expiredDeadlineAndDisabledProfileNeverSend(){
        var enabled=new SimulatorClient(json,properties(true),"http://127.0.0.1:8011","s".repeat(32));
        assertThatThrownBy(()->enabled.generate("r","Question",json.array(),"a".repeat(64),0)).hasMessage("request_deadline_exceeded");
        var disabled=new SimulatorClient(json,properties(false),"http://127.0.0.1:8011","s".repeat(32));
        assertThatThrownBy(()->disabled.generate("r","Question",json.array(),"a".repeat(64),Long.MAX_VALUE)).hasMessage("not_found");
    }
}
