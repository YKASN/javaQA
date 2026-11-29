package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.http.HttpSession;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ChatService {
    final Store store; final Json json; final AttachmentService files;final ExecutionRegistry executions;
    final org.springframework.transaction.support.TransactionTemplate transactions;
    final MemoryService memoryService;
    final EvidenceAuthorization evidenceAuthorization;
    final AnswerOrchestrator answers;
    final ChatContextReader contexts;
    @org.springframework.beans.factory.annotation.Autowired RedisChatTurns redisTurns;
    ChatService(Store store,Json json,AttachmentService files,ExecutionRegistry executions,org.springframework.transaction.PlatformTransactionManager manager,MemoryService memoryService,EvidenceAuthorization evidenceAuthorization,AnswerOrchestrator answers,ChatContextReader contexts){this.store=store;this.json=json;this.files=files;this.executions=executions;this.transactions=new org.springframework.transaction.support.TransactionTemplate(manager);this.memoryService=memoryService;this.evidenceAuthorization=evidenceAuthorization;this.answers=answers;this.contexts=contexts;}
    record Turn(String actor,String chat,String message,String assistant,int sequence,int revision,String mode,JsonNode parts,String execution,String token,ArrayNode redisHistory,boolean existingUser) {
        Turn(String actor,String chat,String message,String assistant,int sequence,int revision,String mode,JsonNode parts,String execution,String token){
            this(actor,chat,message,assistant,sequence,revision,mode,parts,execution,token,null,false);
        }
    }
    ObjectNode authored(){var node=json.object().put("schema_version","evidence.provenance.v1").put("complete",true);node.set("dependencies",json.array());return node;}
    ObjectNode part(String type,JsonNode data){var part=json.object().put("type",type);part.set("data",data);return part;}
    String text(JsonNode parts){return ChatContextReader.text(parts);}
    JsonNode proof(JsonNode parts){for(JsonNode part:parts)if("data-evidence-provenance".equals(part.path("type").asText()))return part.path("data");return json.object();}
    void verifyParts(String actor,String chat,JsonNode parts){
        evidenceAuthorization.verifyProvenance(actor,chat,proof(parts));
    }
    @Transactional
    ObjectNode create(String actor,JsonNode body,boolean temporary) {
        store.user(actor);
        if(!redisTurns.enabled && store.history!=null)store.history.admit();
        String query=Json.text(body,"input","").trim(),mode=Json.text(body,"weight_mode","fast");
        if(query.length()>16000 || !List.of("fast","thinking","auto").contains(mode))throw new ApiException(422,"invalid_chat_input");
        var selected=Json.strings(body.path("attachment_ids"),10);var accepted=Json.strings(body.path("accepted_needs_review_ids"),10);
        if(query.isEmpty() && selected.isEmpty())throw new ApiException(422,"message_required");
        if(query.isEmpty())query="Analyze the uploaded files.";
        String id=Json.id();long now=Json.now();
        String title=redisTurns.enabled?RedisChatTurns.DRAFT_TITLE:query.substring(0,Math.min(80,query.length()));
        store.db.update("INSERT INTO app_chats(id,owner_id,title,weight_mode,created_at,updated_at,temporary) VALUES(?,?,?,?,?,?,?)",id,actor,title,mode,now,now,temporary);
        for(String attachment:selected){
            var file=files.owned(actor,attachment);
            if(!"draft".equals(store.str(file,"scope")) || file.get("chat_id")!=null)throw new ApiException(409,"attachment_scope_mismatch");
            ready(file,accepted);
            store.db.update("UPDATE app_attachments SET scope='chat',chat_id=? WHERE id=? AND owner_id=?",id,attachment,actor);
        }
        ArrayNode parts=userParts(actor,id,query,selected,accepted,body.path("knowledge_base_retrieval_enabled").asBoolean(true));
        if(redisTurns.enabled)redisTurns.draft(id,1,Json.id(),parts);
        else store.addMessage(id,Json.id(),"user",parts,1);
        return store.chat(store.owned(actor,id));
    }
    private void ready(Map<String,Object> file,List<String> accepted){
        String status=store.str(file,"status");
        if(!status.equals("ready") && !(status.equals("needs_review") && accepted.contains(store.str(file,"id"))))throw new ApiException(409,"attachments_not_ready");
    }
    ArrayNode userParts(String actor,String chat,String query,List<String> ids,List<String> reviewed,boolean retrieval){
        ArrayNode parts=json.array();parts.add(json.object().put("type","text").put("text",query));parts.add(part("data-evidence-provenance",authored()));
        parts.add(part("data-chat-preferences",json.object().put("knowledge_base_retrieval_enabled",retrieval).put("exploration_mode","auto")));
        for(String id:ids){var file=files.authorized(actor,chat,id);ready(file,reviewed);
            parts.add(part("data-attachment",json.object().put("attachment_id",id).put("filename",store.str(file,"filename")).put("mime_type",store.str(file,"mime_type")).put("status",store.str(file,"status")).put("accepted_review",reviewed.contains(id))));}
        return parts;
    }
    @Transactional
    Turn prepare(String actor,String chat,JsonNode body,HttpSession session) {
        var row=store.one("SELECT * FROM app_chats WHERE id=? AND owner_id=? FOR UPDATE",chat,actor);store.user(actor);
        if(!redisTurns.enabled){store.repairHistory(chat);if(store.history!=null)store.history.admit();}
        if(store.flag(row,"busy"))throw new ApiException(409,"chat_busy");
        JsonNode messages=body.path("messages");if(!messages.isArray() || messages.isEmpty() || messages.size()>100)throw new ApiException(422,"invalid_messages");
        JsonNode last=messages.get(messages.size()-1);if(!"user".equals(last.path("role").asText()))throw new ApiException(422,"last_message_must_be_user");
        String id=Json.required(last,"id",200),query=text(last.path("parts")).trim();
        if(!id.matches("[a-zA-Z0-9:_-]{1,200}") || query.isBlank() || query.length()>16000)throw new ApiException(422,"invalid_query");
        if(redisTurns.enabled)return prepareRedis(actor,chat,row,last,id,query,session);
        ArrayNode parts;int sequence;
        var existing=store.db.queryForList("SELECT * FROM app_messages WHERE id=? AND chat_id=? AND role='user'",id,chat);
        if(!existing.isEmpty()){
            if(!text(json.read(store.str(existing.getFirst(),"parts"))).trim().equals(query))throw new ApiException(409,"message_content_conflict");
            if(!store.db.queryForList("SELECT id FROM app_messages WHERE id=?",id+":assistant").isEmpty())throw new ApiException(409,"answer_already_saved");
            sequence=store.number(existing.getFirst(),"seq");
            if(store.db.queryForObject("SELECT MAX(seq) FROM app_messages WHERE chat_id=?",Integer.class,chat)!=sequence)throw new ApiException(409,"message_is_not_latest");
            parts=(ArrayNode)json.read(store.str(existing.getFirst(),"parts"));
        } else {
            parts=requestParts(actor,chat,last,query);
            store.addMessage(chat,id,"user",parts,store.number(row,"revision"));
            store.repairHistory(chat);
            sequence=store.number(store.one("SELECT seq FROM app_messages WHERE id=?",id),"seq");
        }
        int revision=store.number(row,"revision");String execution=Json.id(),token=Json.id()+Json.id();
        store.db.update("UPDATE app_chats SET busy=TRUE,updated_at=? WHERE id=?",Json.now(),chat);
        executions.register(execution,actor,chat,revision,token,session);
        return new Turn(actor,chat,id,id+":assistant",sequence,revision,store.str(row,"weight_mode"),parts,execution,token);
    }
    private ArrayNode requestParts(String actor,String chat,JsonNode last,String query){
        var ids=new ArrayList<>(Json.strings(last.path("metadata").path("attachmentIds"),10));
        var accepted=new ArrayList<>(Json.strings(last.path("metadata").path("acceptedNeedsReviewIds"),10));
        if(last.path("parts").isArray())for(JsonNode p:last.path("parts"))if("data-attachment".equals(p.path("type").asText())){
            String attachment=Json.text(p.path("data"),"attachment_id","");if(!ids.contains(attachment))ids.add(attachment);
            if(p.path("data").path("accepted_review").asBoolean() && !accepted.contains(attachment))accepted.add(attachment);
        }
        if(ids.size()>10)throw new ApiException(422,"too_many_attachments");
        return userParts(actor,chat,query,ids,accepted,last.path("metadata").path("knowledgeBaseRetrievalEnabled").asBoolean(true));
    }

    private Turn prepareRedis(String actor,String chat,Map<String,Object> row,JsonNode last,String id,String query,HttpSession session){
        if(!"sync".equals(store.str(row,"history_mode")) && ((Number)row.get("event_offset")).longValue()>0)
            throw new ApiException(409,"history_migration_required");
        int revision=store.number(row,"revision");
        var history=redisTurns.history(chat,revision).deepCopy();
        boolean existing=false;
        JsonNode parts=null;
        for(int i=0;i<history.size();i++)if(id.equals(history.get(i).path("id").asText())){
            if(i!=history.size()-1 || !"user".equals(history.get(i).path("role").asText()))
                throw new ApiException(409,"answer_already_saved");
            parts=history.remove(i).path("parts");existing=true;break;
        }
        var draft=redisTurns.draft(chat,revision);
        if(parts==null && draft!=null && id.equals(draft.path("id").asText()))parts=draft.path("parts");
        if(parts==null)parts=requestParts(actor,chat,last,query);
        if(!text(parts).trim().equals(query))throw new ApiException(409,"message_content_conflict");
        String execution=Json.id(),token=Json.id()+Json.id();
        redisTurns.start(chat,revision,execution,redisTurns.message(id,"user",parts));
        executions.registerRedisTurn(execution,actor,chat,revision,token,session);
        return new Turn(actor,chat,id,id+":assistant",history.size()+1,revision,store.str(row,"weight_mode"),parts,execution,token,history,existing);
    }

    ObjectNode memoryMessage(Map<String,Object> row,int revision){
        return memoryMessage(row,revision,json.read(store.str(row,"parts")));
    }
    private ObjectNode memoryMessage(Map<String,Object> row,int revision,JsonNode parts){
        var proof=proof(parts);
        ObjectNode message=json.object().put("id",store.str(row,"id")).put("sequence",store.number(row,"seq")).put("revision",revision)
            .put("role",store.str(row,"role")).put("content",text(parts)).put("provenance_complete",true);
        message.set("source_dependencies",proof.path("dependencies"));return message;
    }
    ObjectNode request(Turn turn){
        ObjectNode memory=json.object().put("authorization","java-history-text-v1");memory.set("actor",json.object().put("user_id",turn.actor()).put("authenticated",true));
        memory.put("chat_id",turn.chat()).put("revision",turn.revision()).put("current_message_id",turn.message()).put("current_sequence",turn.sequence());
        ArrayNode tail=json.array();
        if(turn.redisHistory()!=null){
            var current=store.owned(turn.actor(),turn.chat());
            if(store.number(current,"revision")!=turn.revision())throw new ApiException(409,"chat_changed");
            int sequence=0;
            for(JsonNode row:turn.redisHistory()){
                sequence++;
                String content=text(row.path("parts"));
                if(!content.isBlank())tail.add(json.object().put("id",row.path("id").asText()).put("sequence",sequence)
                    .put("revision",turn.revision()).put("role",row.path("role").asText()).put("content",content));
            }
        }else{
            var history=ContextTrace.measure("window_total",()->contexts.forModel(turn.actor(),turn.chat(),turn.sequence()));
            long tailStart=System.nanoTime();
            for(var row:history){
                String role=store.str(row,"role");
                if(store.number(row,"seq")>=turn.sequence() || !List.of("user","assistant").contains(role))continue;
                String content=row.containsKey("context_text")?store.str(row,"context_text"):text(json.read(store.str(row,"parts")));
                if(content.isBlank())continue;
                tail.add(json.object().put("id",store.str(row,"id")).put("sequence",store.number(row,"seq"))
                    .put("revision",turn.revision()).put("role",role).put("content",content));
            }
            ContextTrace.record("memory_tail",tailStart);
        }
        memory.set("tail",tail);memory.set("snapshot",com.fasterxml.jackson.databind.node.NullNode.instance);
        memory.set("source_dependencies",json.array());
        boolean retrieval=true;ArrayNode ids=json.array();
        for(JsonNode part:turn.parts()){
            if("data-chat-preferences".equals(part.path("type").asText()))retrieval=part.path("data").path("knowledge_base_retrieval_enabled").asBoolean(true);
            if("data-attachment".equals(part.path("type").asText()))ids.add(part.path("data").path("attachment_id").asText());
        }
        ObjectNode request=json.object().put("query",text(turn.parts())).put("user_id",turn.actor()).put("session_id",turn.chat())
            .put("weight_mode",turn.mode()).put("retrieval_mode","hybrid").put("exploration_mode","auto").put("knowledge_base_retrieval_enabled",retrieval).put("is_first_message",turn.sequence()==1);
        request.set("memory_context",memory);ObjectNode attachment=json.object();attachment.set("allowed_attachment_ids",ids);attachment.set("selected_attachment_ids",ids);request.set("attachment_context",attachment);
        return request;
    }
    void execute(Turn turn,OutputStream output) {
        try {
            executions.check(turn.execution(),turn.token(),turn.actor());
            StringBuilder answer=new StringBuilder();JsonNode[] proof={null},citations={json.array()},claims={json.array()},done={null};
            frame(output,Map.of("type","data-run-progress","transient",true,"data",Map.of("stage","generating")));
            answers.chat(turn.actor(),request(turn),turn.execution(),turn.token(),(name,data)->{
                executions.check(turn.execution(),turn.token(),turn.actor());
                switch(name){
                    case "source" -> {proof[0]=data.path("evidence_provenance");if(!proof[0].path("complete").asBoolean())throw new ApiException(409,"source_provenance_incomplete");}
                    case "token" -> {answer.append(data.path("content").asText());if(answer.length()>100000)throw new ApiException(502,"answer_too_large");}
                    case "answer" -> {answer.setLength(0);answer.append(data.path("content").asText());}
                    case "citations" -> citations[0]=data;
                    case "answer-claims" -> claims[0]=data;
                    case "done" -> {done[0]=data;proof[0]=data.path("evidence_provenance");}
                    case "error" -> throw new ApiException(502,"python_answer_failed");
                    default -> { /* Unreleased drafts and internal reasoning are not forwarded. */ }
                }
            });
            if(done[0]==null)throw new ApiException(502,"incomplete_python_stream");
            String status=done[0].path("status").asText();
            if(!List.of("success","clarification_required","no_relevant_context").contains(status))throw new ApiException(502,"answer_rejected");
            if(status.equals("no_relevant_context")) {
                frame(output,Map.of("type","data-answer-status","data",Map.of("status",status,"persisted",false)));
                emitText(output,"status:"+turn.assistant(),"The accessible knowledge base does not contain enough evidence to answer this question.");
            } else {
                if(proof[0]==null || !proof[0].path("complete").asBoolean() || !proof[0].path("dependencies").isArray())throw new ApiException(409,"source_provenance_incomplete");
                if(answer.isEmpty() || answer.length()>100000)throw new ApiException(502,"empty_answer");
                ArrayNode display=json.array();
                if(!citations[0].isArray())throw new ApiException(502,"invalid_citations");
                for(JsonNode value:citations[0]){
                    if(!covered(value,proof[0].path("dependencies")))throw new ApiException(409,"citation_not_bound");
                    ObjectNode citation=value.deepCopy();citation.put("index",value.path("citation_id").asInt()).put("chunk_text",value.path("snippet").asText());display.add(citation);
                }
                evidenceAuthorization.verifyProvenance(turn.actor(),turn.chat(),proof[0]);
                executions.check(turn.execution(),turn.token(),turn.actor());
                ArrayNode parts=json.array();parts.add(json.object().put("type","text").put("text",answer.toString()));
                ObjectNode search=json.object().put("type","tool-rag_search").put("toolCallId",turn.assistant()).put("state","output-available");search.set("input",json.object().put("query",text(turn.parts())));search.set("output",display);parts.add(search);
                parts.add(part("data-evidence-provenance",proof[0]));
                if(claims[0].isArray() && !claims[0].isEmpty())parts.add(part("data-answer-claims",claims[0]));
                persist(turn,parts);
                if(store.flag(store.owned(turn.actor(),turn.chat()),"temporary"))frame(output,Map.of("type","data-temp-chat","data",Map.of("chatId",turn.chat(),"messageIds",List.of(turn.message(),turn.assistant()))));
                frame(output,Map.of("type","start","messageId",turn.assistant()));
                frame(output,Map.of("type","tool-input-available","toolCallId",turn.assistant(),"toolName","rag_search","input",Map.of("query",text(turn.parts()))));
                frame(output,Map.of("type","tool-output-available","toolCallId",turn.assistant(),"output",display));
                frame(output,part("data-evidence-provenance",proof[0]));
                if(claims[0].isArray() && !claims[0].isEmpty())frame(output,part("data-answer-claims",claims[0]));
                frame(output,Map.of("type","text-start","id",turn.assistant()));
                // Verified text may be delivered in chunks; no draft is persisted or released.
                for(int start=0;start<answer.length();){int end=Math.min(answer.length(),start+64);if(end<answer.length() && Character.isHighSurrogate(answer.charAt(end-1)))end--;frame(output,Map.of("type","text-delta","id",turn.assistant(),"delta",answer.substring(start,end)));start=end;}
                frame(output,Map.of("type","text-end","id",turn.assistant()));
            }
            frame(output,Map.of("type","finish"));output.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));output.flush();

        }catch(Exception error){
            String message=error instanceof ApiException?error.getMessage():"answer_unavailable";
            message=switch(message){
                case "model_capacity_full","model_queue_timeout","python_rpc_capacity" -> "The service is busy. Please try again shortly.";
                case "model_user_limit" -> "Too many active requests. Please wait for an earlier request to finish.";
                case "python_answer_failed","model_circuit_open","model_provider_unavailable" -> "The model service is temporarily unavailable. Please try again shortly.";
                case "model_admission_interrupted" -> "The request was interrupted. Please try again.";
                default -> message;
            };
            try{frame(output,Map.of("type","error","errorText",message));output.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));output.flush();}catch(IOException ignored){}
        }finally{
            try{
                if(turn.redisHistory()!=null){
                    try{redisTurns.release(turn);}catch(org.springframework.dao.DataAccessException unavailable){/* Lease expires if Redis is down. */}
                }
                else store.db.update("UPDATE app_chats SET busy=FALSE WHERE id=? AND revision=?",turn.chat(),turn.revision());
            }finally{executions.release(turn.execution());}
        }
    }
    private boolean covered(JsonNode citation,JsonNode dependencies){
        if(!citation.path("content_hash").isTextual() || !citation.path("evidence_ref").isTextual())return false;
        for(JsonNode dependency:dependencies)if(dependency.path("doc_id").asText().equals(citation.path("doc_id").asText())
            && dependency.path("source_type").asText("knowledge").equals(citation.path("source_type").asText("knowledge"))
            && dependency.path("content_hash").asText().equals(citation.path("content_hash").asText())
            && dependency.path("content_kind").asText("excerpt").equals(citation.path("content_kind").asText("excerpt"))
            && dependency.path("version").asText().equals(citation.hasNonNull("source_version")?citation.path("source_version").asText():citation.path("version").asText()))return true;
        return false;
    }
    @Transactional
    public void persist(Turn turn,ArrayNode parts){
        transactions.executeWithoutResult(transaction->{
        var row=store.one("SELECT * FROM app_chats WHERE id=? AND owner_id=? FOR UPDATE",turn.chat(),turn.actor());store.user(turn.actor());
        if(store.number(row,"revision")!=turn.revision())throw new ApiException(409,"chat_changed");
        if(turn.redisHistory()!=null){redisTurns.complete(turn,parts);return;}
        if(!store.flag(row,"busy"))throw new ApiException(409,"chat_changed");
        store.addMessage(turn.chat(),turn.assistant(),"assistant",parts,turn.revision());
        store.db.update("UPDATE app_chats SET updated_at=? WHERE id=?",Json.now(),turn.chat());
        });
    }
    void frame(OutputStream output,Object value)throws IOException{output.write(("data: "+json.write(value)+"\n\n").getBytes(StandardCharsets.UTF_8));output.flush();}
    void emitText(OutputStream output,String id,String text)throws IOException{
        frame(output,Map.of("type","start","messageId",id));frame(output,Map.of("type","text-start","id",id));frame(output,Map.of("type","text-delta","id",id,"delta",text));frame(output,Map.of("type","text-end","id",id));
    }
}
