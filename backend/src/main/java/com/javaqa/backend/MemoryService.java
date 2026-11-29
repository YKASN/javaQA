package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Java owns Memory records. Python proposes a pure compaction plan only. */
@Service
class MemoryService {
    private final Store store;private final Json json;private final PythonClient python;private final TransactionTemplate transactions;
    private final EvidenceAuthorization evidenceAuthorization;
    private final ExecutionRegistry executions;
    MemoryService(Store store,Json json,PythonClient python,PlatformTransactionManager manager,EvidenceAuthorization evidenceAuthorization,ExecutionRegistry executions){this.store=store;this.json=json;this.python=python;this.transactions=new TransactionTemplate(manager);this.evidenceAuthorization=evidenceAuthorization;this.executions=executions;}
    JsonNode snapshot(String actor,String chat,int revision){
        store.owned(actor,chat);
        var rows=store.db.queryForList("SELECT payload FROM app_snapshots WHERE chat_id=? AND revision=?",chat,revision);
        if(rows.isEmpty())return NullNode.instance;
        JsonNode value=json.read(store.str(rows.getFirst(),"payload"));
        try{
            if(!value.path("provenance_complete").isBoolean() || !value.path("provenance_complete").booleanValue())throw new ApiException(409,"source_provenance_incomplete");
            evidenceAuthorization.verify(actor,chat,value.path("source_dependencies"));return value;
        }
        catch(ApiException error){if(List.of(403,404,409,410).contains(error.status))return NullNode.instance;throw error;}
    }
    void compact(ChatService service,ChatService.Turn turn){
        if(turn.mode().equals("fast"))return;
        try{
            JsonNode previous=snapshot(turn.actor(),turn.chat(),turn.revision());
            ArrayNode messages=json.array();
            for(var row:store.messages(turn.chat())){
                service.verifyParts(turn.actor(),turn.chat(),json.read(store.str(row,"parts")));
                messages.add(service.memoryMessage(row,turn.revision()));
            }
            ObjectNode body=json.object().put("chat_id",turn.chat()).put("revision",turn.revision());
            body.set("actor",json.object().put("user_id",turn.actor()).put("authenticated",true));body.set("messages",messages);body.set("active_snapshot",previous);
            JsonNode plan=python.json("POST","/api/internal/memory/compaction-plan",turn.actor(),body,turn.execution(),turn.token(),executions.deadline(turn.execution(),turn.token(),turn.actor()));
            if(!plan.path("should_compact").asBoolean() || !plan.path("new_snapshot").path("provenance_complete").asBoolean())return;
            JsonNode candidate=plan.path("new_snapshot");evidenceAuthorization.verify(turn.actor(),turn.chat(),candidate.path("source_dependencies"));
            ObjectNode next=json.object().put("id",Json.id()).put("version",previous.isNull()?1:previous.path("version").asInt()+1)
                .put("revision",turn.revision()).put("covered_to_sequence",candidate.path("covered_to_sequence").asInt()).put("summary",candidate.path("summary").asText()).put("provenance_complete",true);
            next.set("source_dependencies",candidate.path("source_dependencies"));
            transactions.executeWithoutResult(transaction->{
                var chat=store.one("SELECT * FROM app_chats WHERE id=? AND owner_id=? FOR UPDATE",turn.chat(),turn.actor());
                if(store.number(chat,"revision")!=turn.revision())return;
                var current=store.db.queryForList("SELECT payload FROM app_snapshots WHERE chat_id=?",turn.chat());
                if(previous.isNull()!=current.isEmpty())return;
                if(!current.isEmpty() && !json.read(store.str(current.getFirst(),"payload")).path("id").asText().equals(previous.path("id").asText()))return;
                store.db.update("DELETE FROM app_snapshots WHERE chat_id=?",turn.chat());
                store.db.update("INSERT INTO app_snapshots(chat_id,revision,version,payload) VALUES(?,?,?,?)",turn.chat(),turn.revision(),next.path("version").asInt(),json.write(next));
            });
        }catch(RuntimeException ignored){ /* Optional compaction cannot invalidate an already durable answer. */ }
    }
}
