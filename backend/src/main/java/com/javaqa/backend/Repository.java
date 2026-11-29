package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class Store {
    final MyBatisDatabase db;
    final Json json;
    final ChatHistory history;
    final IdentityState identities;
    Store(MyBatisDatabase db, Json json) { this(db,json,null); }
    Store(MyBatisDatabase db, Json json,ChatHistory history) { this(db,json,history,null); }
    @org.springframework.beans.factory.annotation.Autowired
    Store(MyBatisDatabase db, Json json,ChatHistory history,IdentityState identities) { this.db = db; this.json = json;this.history=history;this.identities=identities; }
    Map<String,Object> one(String sql, Object... args) {
        List<Map<String,Object>> rows = db.queryForList(sql, args);
        if (rows.isEmpty()) throw new ApiException(404, "resource_not_found");
        return rows.getFirst();
    }
    String str(Map<String,Object> row, String key) { Object value = row.get(key); return value == null ? null : value.toString(); }
    int number(Map<String,Object> row, String key) { return ((Number)row.get(key)).intValue(); }
    boolean flag(Map<String,Object> row, String key) { Object value=row.get(key);return Boolean.TRUE.equals(value) || value instanceof Number number && number.intValue()!=0; }
    Map<String,Object> user(String id) {
        return ContextTrace.measure("store_user",()->userRow(id));
    }
    private Map<String,Object> userRow(String id) {
        var row = identities==null?one("SELECT * FROM app_users WHERE id=?",id):identities.user(id,()->one("SELECT * FROM app_users WHERE id=?",id));
        if (flag(row,"disabled")) throw new ApiException(403,"actor_disabled");
        return row;
    }
    ObjectNode userView(Map<String,Object> row) {
        return json.object().put("id",str(row,"id")).put("username",str(row,"username"))
            .put("name",str(row,"name")).put("email",str(row,"email")).put("avatar","")
            .put("role",str(row,"role")).put("disabled",flag(row,"disabled"));
    }
    Map<String,Object> owned(String actor, String id) {
        return ContextTrace.measure("store_owned",()->ownedRow(actor,id));
    }
    private Map<String,Object> ownedRow(String actor,String id) {
        if(identities!=null && identities.enabled){
            var rows=identities.owned(actor,id,()->one("SELECT * FROM app_users WHERE id=?",actor),()->one("SELECT * FROM app_chats WHERE id=?",id));
            if(flag(rows.getFirst(),"disabled"))throw new ApiException(403,"actor_disabled");
            if(!actor.equals(str(rows.get(1),"owner_id")))throw new ApiException(404,"resource_not_found");
            return rows.get(1);
        }
        user(actor);
        return one("SELECT * FROM app_chats WHERE id=? AND owner_id=?", id,actor);
    }
    ObjectNode chat(Map<String,Object> row) {
        return json.object().put("id",str(row,"id")).put("title",str(row,"title"))
            .put("weightMode",str(row,"weight_mode")).put("visibility",str(row,"visibility"))
            .put("isBranch",row.get("parent_chat_id")!=null).put("parentChatId",str(row,"parent_chat_id"))
            .put("createdAt",java.time.Instant.ofEpochMilli(((Number)row.get("created_at")).longValue()).toString())
            .put("updatedAt",java.time.Instant.ofEpochMilli(((Number)row.get("updated_at")).longValue()).toString());
    }
    ObjectNode message(Map<String,Object> row) {
        var node = json.object().put("id",str(row,"id")).put("role",str(row,"role"))
            .put("sequence",number(row,"seq")).put("isFavorite",flag(row,"is_favorite"));
        node.set("parts",json.read(str(row,"parts"))); return node;
    }
    List<Map<String,Object>> messages(String chat) {
        repairHistory(chat);
        return db.queryForList("SELECT * FROM app_messages WHERE chat_id=? ORDER BY seq",chat);
    }
    void repairHistory(String chat){if(history!=null)history.repair(chat);}
    Map<String,Object> messageRow(String id){if(history!=null)history.repairMessage(id);return one("SELECT * FROM app_messages WHERE id=?",id);}
    void addMessage(String chat,String id,String role,JsonNode parts,int revision) {
        if(history!=null){history.append(chat,id,role,parts,revision);return;}
        int seq = db.queryForObject("SELECT COALESCE(MAX(seq),0)+1 FROM app_messages WHERE chat_id=?",Integer.class,chat);
        db.update("INSERT INTO app_messages(id,chat_id,seq,revision,role,parts,created_at) VALUES(?,?,?,?,?,?,?)",
            id,chat,seq,revision,role,json.write(parts),Json.now());
    }
}
