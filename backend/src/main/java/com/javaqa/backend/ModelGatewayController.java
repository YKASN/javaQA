package com.javaqa.backend;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class ModelGatewayController {
    private final ModelGateway gateway;private final ModelGuardSettings s;private final Json json;
    ModelGatewayController(ModelGateway gateway,ModelGuardSettings s,Json json){this.gateway=gateway;this.s=s;this.json=json;}
    @PostMapping("/internal/python/model/chat/completions")
    ResponseEntity<byte[]> call(HttpServletRequest request,
        @RequestHeader("X-Model-Gateway-Token") String secret,@RequestHeader("X-User-ID") String actor,
        @RequestHeader("X-Backend-Execution-ID") String execution,@RequestHeader("X-Backend-Execution-Token") String token,
        @RequestHeader("X-Model-Attempt-ID") String attempt)throws IOException{
        if(s.gatewayToken.length()<32 || !Json.equal(s.gatewayToken,secret))throw new ApiException(403,"model_gateway_authentication_required");
        byte[] raw=request.getInputStream().readNBytes(ModelGateway.MAX_BODY+1);
        if(raw.length>ModelGateway.MAX_BODY)throw new ApiException(413,"model_payload_too_large");
        ObjectNode payload;
        try{var value=json.mapper.readTree(raw);if(!(value instanceof ObjectNode object))throw new IllegalArgumentException();payload=object;}
        catch(Exception invalid){throw new ApiException(422,"invalid_model_payload");}
        var reply=gateway.exchange(actor,execution,token,attempt,payload);
        return ResponseEntity.status(reply.status()).contentType(MediaType.parseMediaType(reply.contentType())).header("Cache-Control","no-store").body(reply.body());
    }
}
