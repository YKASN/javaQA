package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SimulatorHttpProtocolTest {
    @Test void loopbackSimulatorUsesHttp11WithoutAnUnsupportedH2cUpgrade()throws Exception{
        var upgrade=new AtomicReference<String>();var authorization=new AtomicReference<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/select-question",e->{
            upgrade.set(e.getRequestHeaders().getFirst("Upgrade"));authorization.set(e.getRequestHeaders().getFirst("Authorization"));
            e.getRequestBody().readAllBytes();byte[] body="{\"simulated\":true,\"selected_id\":\"known\"}".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();});server.start();
        var json=new Json(new ObjectMapper());var props=mock(BackendProperties.class);when(props.performanceTestEnabled()).thenReturn(true);
        try(var client=new SimulatorClient(json,props,"http://127.0.0.1:"+server.getAddress().getPort(),"s".repeat(32))){
            var listing=json.object();listing.set("entries",json.array());listing.set("allowed_spaces",json.array());
            assertThat(client.select("Question",listing,System.currentTimeMillis()+2000)).isEqualTo("known");
            assertThat(upgrade.get()).isNull();assertThat(authorization.get()).isEqualTo("Bearer "+"s".repeat(32));
        }finally{server.stop(0);}
    }
}
