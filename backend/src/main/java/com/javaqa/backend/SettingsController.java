package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.security.Principal;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
class SettingsController {
    private final Store store;private final Json json;private final PythonClient python;
    SettingsController(Store store,Json json,PythonClient python){this.store=store;this.json=json;this.python=python;}
    ObjectNode defaults(){return json.object().put("theme","system").put("primaryColor","blue").put("neutralColor","zinc").put("language","en-US").put("notificationsEnabled",true).put("autoSaveChats",true).put("fontSize","medium")
        .put("styleTone","Default").put("customInstructions","").put("nickname","").put("occupation","").put("details","");}
    @GetMapping("/api/settings/llm") Object models(Principal actor){return python.json("GET","/api/internal/model-info",actor.getName(),null);}
    @GetMapping("/api/settings") Object get(Principal actor){var rows=store.db.queryForList("SELECT payload FROM app_preferences WHERE user_id=?",actor.getName());return rows.isEmpty()?defaults():json.read(store.str(rows.getFirst(),"payload"));}
    @PostMapping("/api/settings") @Transactional Object save(Principal actor,@RequestBody JsonNode body){
        if(!body.isObject() || body.size()>12)throw new ApiException(422,"invalid_settings");
        ObjectNode settings=(ObjectNode)get(actor);
        body.fields().forEachRemaining(entry->{
            String name=entry.getKey();JsonNode value=entry.getValue();
            if(!settings.has(name))throw new ApiException(422,"unknown_setting");
            if(name.equals("notificationsEnabled") || name.equals("autoSaveChats")){if(!value.isBoolean())throw new ApiException(422,"invalid_setting");}
            else if(!value.isTextual() || value.asText().length()>(List.of("customInstructions","details").contains(name)?6000:200))throw new ApiException(422,"invalid_setting");
            if(name.equals("theme") && !List.of("system","light","dark").contains(value.asText()))throw new ApiException(422,"invalid_theme");
            if(name.equals("fontSize") && !List.of("small","medium","large").contains(value.asText()))throw new ApiException(422,"invalid_font_size");
            settings.set(name,value);
        });
        store.db.update("DELETE FROM app_preferences WHERE user_id=?",actor.getName());store.db.update("INSERT INTO app_preferences(user_id,payload) VALUES(?,?)",actor.getName(),json.write(settings));return settings;
    }
    @PostMapping("/api/telemetry") Object telemetry(){return Map.of("accepted",true);}
}
