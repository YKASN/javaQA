package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Server-owned two-level department policy. */
@Service
@org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
class DepartmentAccess {
    private volatile JsonNode config;
    private final Json json;
    private final PersistenceMapper mapper;
    private final String legacyPath;
    synchronized void reload(){
        if(mapper==null)return;
        var row=mapper.object("configuration","department-access");
        if(row==null && !legacyPath.isBlank())throw new IllegalStateException("department_policy_database_migration_required");
        config=validated(row==null?json.object():json.read(row.get("payload").toString()));
    }
    @Autowired DepartmentAccess(Json json,PersistenceMapper mapper,@Value("${javaqa.department-access-file:}") String legacyPath){this.json=json;this.mapper=mapper;this.legacyPath=legacyPath;reload();}
    DepartmentAccess(Json json,JsonNode snapshot){this.json=json;this.mapper=null;this.legacyPath="";this.config=validated(snapshot);}
    static JsonNode validated(JsonNode config){
        if(!config.isObject())throw new IllegalArgumentException("invalid_department_policy");
        if(!config.isEmpty()){
            if(!config.path("site").asText().matches("[a-z0-9][a-z0-9.-]*") || !config.path("departments").isObject()
                || config.path("departments").size()<1 || config.path("departments").size()>20 || !config.path("users").isObject())throw new IllegalArgumentException("invalid_department_policy");
            Set<String> keys=new HashSet<>(),ids=new HashSet<>();
            config.path("departments").fields().forEachRemaining(e->{var d=e.getValue();
                if(!d.path("space_key").asText().matches("[A-Za-z0-9_-]{1,100}") || !d.path("space_id").asText().matches("[1-9][0-9]*")
                    || !keys.add(d.path("space_key").asText()) || !ids.add(d.path("space_id").asText()))throw new IllegalArgumentException("invalid_department_spaces");
            });
            config.path("users").fields().forEachRemaining(e->{var p=e.getValue();
                if(e.getKey().isBlank() || !(p.path("role").asText().equals("supervisor") || p.path("role").asText().equals("employee")
                    && config.path("departments").has(p.path("department").asText())))throw new IllegalArgumentException("invalid_department_user");
            });
        }
        return config.deepCopy();
    }

    boolean configured(String actor){return config.path("users").has(actor);}
    String site(){return config.path("site").asText();}
    int level(String actor){if(!configured(actor))return -1;return config.path("users").path(actor).path("role").asText().equals("supervisor")?2:1;}
    String departmentKey(String actor){return config.path("departments").path(config.path("users").path(actor).path("department").asText()).path("space_key").asText();}
    String departmentId(String actor){return config.path("departments").path(config.path("users").path(actor).path("department").asText()).path("space_id").asText();}
    List<Map<String,String>> allSpaces(){
        var result=new ArrayList<Map<String,String>>();
        for(var d:config.path("departments"))result.add(Map.of("site",site(),"space_id",d.path("space_id").asText()));
        return List.copyOf(result);
    }
    String spaceKey(String site,String spaceId){
        if(!site().equals(site))return "";
        for(var d:config.path("departments"))if(spaceId.equals(d.path("space_id").asText()))return d.path("space_key").asText();
        return "";
    }
}
