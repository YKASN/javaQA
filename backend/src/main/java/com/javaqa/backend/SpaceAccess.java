package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Local space grants are application authority; source-native page ACLs are not consulted. */
@Service
class SpaceAccess {
    static final String POLICY="confluence_space_local";
    private final Store store;
    private final DepartmentAccess departments;
    private final CatalogMapper catalog;
    private final Map<String,List<Map<String,String>>> permissions=new HashMap<>();
    synchronized void permissionsChanged(){departments.reload();permissions.clear();}
    private void changedAfterCommit(){
        if(!TransactionSynchronizationManager.isSynchronizationActive()){permissionsChanged();return;}
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit(){permissionsChanged();}
        });
    }
    SpaceAccess(Store store,DepartmentAccess departments,CatalogMapper catalog){this.store=store;this.departments=departments;this.catalog=catalog;}
    static String site(JsonNode node){
        String value=Json.required(node,"site",253);
        if(!value.equals(value.toLowerCase(Locale.ROOT)) || !value.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?"))
            throw new ApiException(422,"invalid_source_site");
        return value;
    }
    static String space(JsonNode node){
        String value=Json.required(node,"space_id",200);
        if(!value.matches("[1-9][0-9]*"))throw new ApiException(422,"invalid_space_id");
        return value;
    }
    static JsonNode rows(JsonNode body,String field){
        JsonNode rows=body.path(field);
        if(!rows.isArray() || rows.isEmpty() || rows.size()>500)throw new ApiException(422,"invalid_catalog_batch");
        return rows;
    }
    synchronized List<Map<String,String>> readableSpaces(String actor){
        store.user(actor);
        if(permissions.containsKey(actor))return permissions.get(actor);
        List<Map<String,Object>> found;
        if(departments.configured(actor)){
            // Supervisor means an explicit set of known company space IDs,
            // never an unrestricted source query or an admin-role bypass.
            var configured=departments.level(actor)==2?departments.allSpaces():List.of(Map.of("site",departments.site(),"space_id",departments.departmentId(actor)));
            permissions.put(actor,configured);return configured;
        }else found=store.db.queryForList(
            "SELECT site,space_id FROM app_space_grants WHERE user_id=? AND can_read=TRUE ORDER BY site,space_id",actor);
        var spaces=new ArrayList<Map<String,String>>();
        for(var row:found)spaces.add(Map.of("site",store.str(row,"site"),"space_id",store.str(row,"space_id")));
        var result=List.copyOf(spaces);permissions.put(actor,result);return result;
    }
    Map<String,Object> access(String actor,JsonNode body){
        var user=store.user(actor);
        List<String> requested=body.hasNonNull("doc_ids")?Json.strings(body.get("doc_ids"),500):null;
        if(requested!=null && requested.isEmpty())return Map.of("policy",POLICY,"allowed_doc_ids",List.of(),"sources",Map.of(),"spaces",List.of(),"role",store.str(user,"role"));
        var spaces=readableSpaces(actor);
        if(spaces.isEmpty())return Map.of("policy",POLICY,"allowed_doc_ids",List.of(),"sources",Map.of(),"spaces",spaces,"role",store.str(user,"role"));
        var args=new ArrayList<Object>();var clauses=new ArrayList<String>();
        for(var space:spaces){clauses.add("(d.site=? AND d.space_id=?)");args.add(space.get("site"));args.add(space.get("space_id"));}
        String scope=" WHERE d.active=TRUE AND ("+String.join(" OR ",clauses)+")";
        if(requested!=null){scope+=" AND d.doc_id IN ("+String.join(",",Collections.nCopies(requested.size(),"?"))+")";args.addAll(requested);}
        var found=store.db.queryForList("SELECT d.doc_id,d.site,d.space_id,d.source_version,d.content_hash FROM app_document_sources d"+scope+" ORDER BY d.doc_id",args.toArray());
        var sources=new LinkedHashMap<String,Object>();
        for(var row:found)sources.put(store.str(row,"doc_id"),Map.of("site",store.str(row,"site"),"space_id",store.str(row,"space_id"),"space_key",departments.spaceKey(store.str(row,"site"),store.str(row,"space_id")),"source_version",store.str(row,"source_version"),"content_hash",store.str(row,"content_hash")));
        return Map.of("policy",POLICY,"allowed_doc_ids",new ArrayList<>(sources.keySet()),"sources",sources,"spaces",spaces,"role",store.str(user,"role"));
    }
    Object searchScope(String actor,JsonNode body){
        var resolved=access(actor,body);
        // The current indexes have doc_id, not canonical numeric space_id.
        // Materialize their filter from Java metadata; never read document bodies.
        var builds=new TreeMap<String,String>();
        for(Object value:(List<?>)resolved.get("allowed_doc_ids"))builds.put(value.toString(),value.toString());
        // Metadata-only read, with no enterprise body scan during retrieval preparation.
        if(!builds.isEmpty())for(var row:store.db.queryForList("SELECT doc_id,active_build_id FROM app_kb_documents WHERE doc_id IN ("+String.join(",",Collections.nCopies(builds.size(),"?"))+")",builds.keySet().toArray())){
            String build=Objects.toString(row.get("active_build_id"),"");if(!build.isEmpty())builds.put(store.str(row,"doc_id"),build);
        }
        return Map.of("policy",POLICY,"scope_type","space_ids","spaces",resolved.get("spaces"),"allowed_doc_ids",resolved.get("allowed_doc_ids"),"builds",builds);
    }
    List<Map<String,Object>> documents(String actor){
        var spaces=readableSpaces(actor);
        if(spaces.isEmpty())return List.of();
        var args=new ArrayList<Object>();var clauses=new ArrayList<String>();
        for(var space:spaces){clauses.add("(site=? AND space_id=?)");args.add(space.get("site"));args.add(space.get("space_id"));}
        // Metadata only, including an explicit site/space predicate for supervisors.
        var rows=store.db.queryForList("SELECT doc_id,site,space_id,title,source_url,space_label,doc_type,last_updated,source_version,content_hash FROM app_document_sources WHERE active=TRUE AND ("+String.join(" OR ",clauses)+") ORDER BY doc_id",args.toArray());
        var result=new ArrayList<Map<String,Object>>();
        for(var row:rows){
            var document=new LinkedHashMap<String,Object>();
            for(String field:List.of("doc_id","site","space_id","title","source_url","doc_type","last_updated","source_version","content_hash"))document.put(field,store.str(row,field));
            document.put("space",store.str(row,"space_label"));result.add(document);
            if(document.get("title")==null)document.put("title",store.str(row,"doc_id"));
        }
        store.user(actor);return result;
    }
    private String metadata(JsonNode row,String key,int max){
        if(!row.hasNonNull(key))return null;
        if(!row.path(key).isTextual() || row.path(key).asText().length()>max)throw new ApiException(422,"invalid_catalog_metadata");
        return row.path(key).asText();
    }
    @Transactional
    public Object grants(JsonNode body){
        for(JsonNode row:rows(body,"grants")){
            String user=Json.required(row,"user_id",200);
            if(user.equals("*") || !row.path("can_read").isBoolean())throw new ApiException(422,"invalid_space_grant");
            catalog.grant(user,site(row),space(row),row.path("can_read").booleanValue(),Json.now());
        }
        changedAfterCommit();
        return Map.of("updated",true,"policy",POLICY);
    }
    @Transactional
    public Object stage(JsonNode body){
        catalogChanged();
        var staged=new LinkedHashMap<String,String>();
        for(JsonNode row:rows(body,"sources")){
            String id=Json.required(row,"doc_id",200),version=Json.required(row,"source_version",200),hash=Json.required(row,"content_hash",64),token=Json.id();
            if(!hash.matches("[a-f0-9]{64}") || staged.containsKey(id))throw new ApiException(422,"invalid_source_snapshot");
            catalog.stage(id,site(row),space(row),version,hash,token,Json.now());
            store.db.update("UPDATE app_document_sources SET title=?,source_url=?,space_label=?,doc_type=?,last_updated=? WHERE doc_id=? AND sync_token=?",
                metadata(row,"title",2000),metadata(row,"source_url",4000),metadata(row,"space",500),metadata(row,"doc_type",200),metadata(row,"last_updated",200),id,token);
            staged.put(id,token);
        }
        return Map.of("tokens",staged);
    }
    @Transactional
    public Object commit(JsonNode body){
        catalogChanged();
        for(JsonNode row:rows(body,"sources")){
            String id=Json.required(row,"doc_id",200),token=Json.required(row,"sync_token",100);
            if(store.db.update("UPDATE app_document_sources SET active=TRUE,updated_at=? WHERE doc_id=? AND sync_token=? AND active=FALSE",Json.now(),id,token)!=1)
                throw new ApiException(409,"catalog_generation_changed");
        }
        return Map.of("committed",true);
    }
    @Transactional
    public Object deactivate(JsonNode body){
        catalogChanged();
        for(String id:Json.strings(body.path("doc_ids"),500))store.db.update("UPDATE app_document_sources SET active=FALSE,sync_token=?,updated_at=? WHERE doc_id=?",Json.id(),Json.now(),id);
        return Map.of("deactivated",true);
    }
    private void catalogChanged(){if(store.history!=null)store.db.update("UPDATE app_chat_cache_state SET catalog_version=catalog_version+1 WHERE id=1");}
}
