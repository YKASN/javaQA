package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.http.*;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
class SessionController {
    private final Store store;
    private final Json json;
    private final BackendProperties properties;
    private final ExecutionRegistry executions;
    SessionController(Store store, Json json, BackendProperties properties) {this(store,json,properties,null);}
    @org.springframework.beans.factory.annotation.Autowired
    SessionController(Store store, Json json, BackendProperties properties,ExecutionRegistry executions) {
        this.store=store; this.json=json; this.properties=properties;this.executions=executions;
    }
    @GetMapping("/api/session")
    Object session(HttpServletRequest request, CsrfToken csrf, Principal principal) {
        csrf.getToken();
        ObjectNode result = json.object();
        if (principal != null) result.set("user",store.userView(store.user(principal.getName())));
        return result;
    }
    @DeleteMapping("/api/session")
    Object logout(HttpServletRequest request) {
        var session=request.getSession(false); if(session!=null){if(executions!=null)executions.cancelSession(session);session.invalidate();}
        return Map.of("success",true);
    }
    @PostMapping("/api/auth/dev-login")
    @Transactional
    Object dev(HttpServletRequest request) {
        if (!properties.allowDevLogin() || !List.of("127.0.0.1","::1","0:0:0:0:0:0:0:1").contains(request.getRemoteAddr()))
            throw new ApiException(404,"not_found");
        return login(request,"dev-user","dev","Development User","dev@localhost.invalid");
    }
    @PostMapping("/api/auth/sso/login")
    @Transactional
    Object sso(HttpServletRequest request, @RequestBody JsonNode body) {
        if(properties.ssoSecret().length()<32)throw new ApiException(503,"sso_gateway_not_configured");
        String stamp=request.getHeader("X-SSO-Timestamp"), nonce=request.getHeader("X-SSO-Nonce"), signature=request.getHeader("X-SSO-Signature");
        if(stamp==null || !stamp.matches("[0-9]{10}") || Math.abs(Instant.now().getEpochSecond()-Long.parseLong(stamp))>60
            || nonce==null || !nonce.matches("[a-zA-Z0-9_-]{20,100}") || signature==null || !signature.matches("[a-f0-9]{64}"))
            throw new ApiException(401,"sso_gateway_proof_invalid");
        try {
            Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(properties.ssoSecret().getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            String expected=HexFormat.of().formatHex(mac.doFinal((stamp+"\n"+nonce+"\n"+json.write(canonical(body))).getBytes(StandardCharsets.UTF_8)));
            if(!Json.equal(expected,signature))throw new ApiException(401,"sso_gateway_proof_invalid");
        } catch(ApiException e){throw e;} catch(Exception e){throw new ApiException(503,"sso_unavailable");}
        store.db.update("DELETE FROM app_sso_nonces WHERE expires_at<?",Instant.now().getEpochSecond());
        try {store.db.update("INSERT INTO app_sso_nonces(nonce,expires_at) VALUES(?,?)",nonce,Instant.now().getEpochSecond()+180);}
        catch(DuplicateKeyException error){throw new ApiException(401,"sso_gateway_proof_replayed");}
        return login(request,Json.required(body,"userId",200),Json.required(body,"username",200),Json.required(body,"name",300),Json.required(body,"email",500));
    }
    private JsonNode canonical(JsonNode node) {
        if(node.isObject()) {
            ObjectNode result=json.object(); List<String> names=new ArrayList<>();node.fieldNames().forEachRemaining(names::add);Collections.sort(names);
            names.forEach(name->result.set(name,canonical(node.get(name)))); return result;
        }
        if(node.isArray()){ArrayNode result=json.array();node.forEach(item->result.add(canonical(item)));return result;}
        return node;
    }
    private Object login(HttpServletRequest request,String id,String username,String name,String email) {
        var users=store.db.queryForList("SELECT * FROM app_users WHERE id=?",id);
        if(users.isEmpty())store.db.update("INSERT INTO app_users(id,username,name,email,role,disabled) VALUES(?,?,?,?,'user',FALSE)",id,username,name,email);
        else {
            store.user(id);
            store.db.update("UPDATE app_users SET username=?,name=?,email=? WHERE id=?",username,name,email,id);
        }
        request.getSession(true);request.changeSessionId();request.getSession().setAttribute("actorId",id);
        return Map.of("success",true,"user",store.userView(store.user(id)));
    }
    @GetMapping("/health") Object health(){return Map.of("status","ok");}
    @GetMapping("/ready") Object ready(){store.db.queryForObject("SELECT COUNT(*) FROM app_users",Long.class);return Map.of("status","ready");}
}
