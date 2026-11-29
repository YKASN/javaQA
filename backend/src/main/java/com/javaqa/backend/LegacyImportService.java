package com.javaqa.backend;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Explicit offline importer. Reads the old H2 and encrypted files without changing them. */
@Service
class LegacyImportService {
    final Store store;final PersistenceMapper mapper;final AttachmentService attachments;
    LegacyImportService(Store store,PersistenceMapper mapper,AttachmentService attachments){this.store=store;this.mapper=mapper;this.attachments=attachments;}
    static final LinkedHashMap<String,List<String>> TABLES=new LinkedHashMap<>();
    static {
        for(String name:List.of("app_users","app_chats","app_messages","app_batches","app_attachments","app_revisions","app_sso_nonces"))TABLES.put(name,List.of(name.equals("app_sso_nonces")?"nonce":"id"));
        TABLES.put("app_votes",List.of("chat_id","message_id"));TABLES.put("app_preferences",List.of("user_id"));TABLES.put("app_snapshots",List.of("chat_id"));
        TABLES.put("app_document_grants",List.of("user_id","doc_id"));TABLES.put("app_space_grants",List.of("user_id","site","space_id"));TABLES.put("app_document_sources",List.of("doc_id"));
        TABLES.put("app_chat_events",List.of("event_id"));TABLES.put("app_chat_outbox",List.of("event_id"));TABLES.put("app_chat_history_inbox",List.of("event_id"));
        TABLES.put("app_chat_history_tombstones",List.of("chat_id"));TABLES.put("app_chat_history_projection",List.of("id"));
    }
    @Transactional
    public Map<String,Object> migrate(String sourceUrl,String user,String password,String attachmentDirectory){
        if(!sourceUrl.startsWith("jdbc:h2:file:") || sourceUrl.toLowerCase(Locale.ROOT).replace('\\','/').contains("/q&a/ai-qa-assistant"))throw new IllegalArgumentException("isolated_h2_source_required");
        long inserted=0,existing=0,blobs=0;var counts=new LinkedHashMap<String,Long>();
        try(var source=DriverManager.getConnection(sourceUrl+";ACCESS_MODE_DATA=r;IFEXISTS=TRUE",user,password)){
            source.setReadOnly(true);
            for(var table:TABLES.entrySet()){
                try(var found=source.getMetaData().getTables(null,"PUBLIC",table.getKey().toUpperCase(Locale.ROOT),null)){if(!found.next())continue;}
                long count=0;
                try(var query=source.createStatement();var rows=query.executeQuery("SELECT * FROM "+table.getKey())){
                    var meta=rows.getMetaData();
                    while(rows.next()){
                        var row=new LinkedHashMap<String,Object>();for(int i=1;i<=meta.getColumnCount();i++)row.put(meta.getColumnLabel(i).toLowerCase(Locale.ROOT),rows.getObject(i));
                        var predicates=table.getValue().stream().map(key->key+"=?").toList();Object[] keys=table.getValue().stream().map(row::get).toArray();
                        var stored=store.db.queryForList("SELECT * FROM "+table.getKey()+" WHERE "+String.join(" AND ",predicates),keys);
                        if(stored.isEmpty()){
                            store.db.update("INSERT INTO "+table.getKey()+"("+String.join(",",row.keySet())+") VALUES("+String.join(",",Collections.nCopies(row.size(),"?"))+")",row.values().toArray());inserted++;
                        } else {
                            for(var field:row.entrySet()){
                                Object actual=stored.getFirst().get(field.getKey()),expected=field.getValue();
                                if(!equivalent(expected,actual))throw new IllegalStateException("legacy_existing_record_conflict_"+table.getKey());
                            }
                            existing++;
                        }
                        count++;
                    }
                }
                counts.put(table.getKey(),count);
            }
            Path directory=Path.of(attachmentDirectory).toAbsolutePath().normalize();
            for(var row:store.db.queryForList("SELECT * FROM app_attachments WHERE deleted=FALSE")){
                String id=store.str(row,"id");if(mapper.blob(id)!=null)continue;
                if(!id.matches("att_[a-f0-9]{32}"))throw new IllegalStateException("legacy_attachment_identity_invalid");
                Path path=directory.resolve(id+".blob");
                if(!path.toRealPath().startsWith(directory.toRealPath()) || Files.isSymbolicLink(path) || Files.size(path)>50L*1024*1024+28)throw new IllegalStateException("legacy_attachment_path_invalid");
                byte[] encrypted=Files.readAllBytes(path);mapper.blobInsert(id,encrypted,Json.hash(encrypted));attachments.content(row);blobs++;
            }
        }catch(java.io.IOException | SQLException error){throw new IllegalStateException("legacy_import_failed_without_source_changes",error);}
        return Map.of("tables",counts,"inserted",inserted,"already_present",existing,"encrypted_blobs",blobs);
    }
    private static boolean equivalent(Object a,Object b){
        if(a==null || b==null)return a==b;
        if(a instanceof Boolean flag && b instanceof Number number)return flag==(number.intValue()!=0);
        if(a instanceof Number first && b instanceof Number second)return new java.math.BigDecimal(first.toString()).compareTo(new java.math.BigDecimal(second.toString()))==0;
        return a.equals(b);
    }
}
