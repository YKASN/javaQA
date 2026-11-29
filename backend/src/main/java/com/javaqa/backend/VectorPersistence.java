package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.DataType;
import io.milvus.param.*;
import io.milvus.param.collection.*;
import io.milvus.param.dml.*;
import io.milvus.param.index.*;
import io.milvus.response.SearchResultsWrapper;
import io.milvus.response.QueryResultsWrapper;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;

/** Milvus connections, schemas and durable writes belong exclusively to Java. */
@Service
class VectorPersistence {
    final Json json;final String host,evidence,sections;final int port;
    private volatile MilvusServiceClient client;
    private final Map<String,Integer> initialized=new HashMap<>();
    private final Object schemaLock=new Object();
    VectorPersistence(Json json,@Value("${javaqa.vector.host:127.0.0.1}") String host,@Value("${javaqa.vector.port:19530}") int port,
            @Value("${javaqa.vector.evidence:javaqa_evidence_java_v1}") String evidence,@Value("${javaqa.vector.sections:javaqa_sections_java_v1}") String sections){
        this.json=json;this.host=host;this.port=port;this.evidence=evidence;this.sections=sections;
        if(evidence.equals(sections) || !evidence.matches("javaqa_[A-Za-z0-9_]{1,100}") || !sections.matches("javaqa_[A-Za-z0-9_]{1,100}"))throw new IllegalArgumentException("isolated_vector_collections_required");
    }
    private synchronized MilvusServiceClient client(){
        if(client==null)client=new MilvusServiceClient(ConnectParam.newBuilder().withHost(host).withPort(port)
            .withConnectTimeout(3,TimeUnit.SECONDS).withRpcDeadline(15,TimeUnit.SECONDS).build());return client;
    }
    String collection(String alias){return switch(alias){case "evidence"->evidence;case "sections"->sections;default->throw new ApiException(422,"invalid_vector_alias");};}
    private <T> T result(R<T> response){if(response.getStatus()!=0 || response.getData()==null)throw new ApiException(503,"vector_database_unavailable");return response.getData();}
    private FieldType text(String name,int length,boolean primary){return FieldType.newBuilder().withName(name).withDataType(DataType.VarChar).withMaxLength(length).withPrimaryKey(primary).withAutoID(false).build();}
    void initialize(String alias,int dimension){
        synchronized(schemaLock){
        if(dimension<1 || dimension>65536)throw new ApiException(422,"invalid_embedding_dimension");
        String name=collection(alias);
        if(initialized.containsKey(name)){if(initialized.get(name)!=dimension)throw new ApiException(409,"embedding_dimension_changed");return;}
        boolean exists=result(client().hasCollection(HasCollectionParam.newBuilder().withCollectionName(name).build()));
        if(!exists){
            var fields=new ArrayList<FieldType>();fields.add(text("id",64,true));
            fields.add(FieldType.newBuilder().withName("embedding").withDataType(DataType.FloatVector).withDimension(dimension).build());
            fields.add(text("doc_id",128,false));fields.add(text("chunk_id",256,false));
            fields.add(FieldType.newBuilder().withName("chunk_index").withDataType(DataType.Int64).build());
            fields.add(text("space",256,false));fields.add(text("doc_type",64,false));fields.add(text("payload",65535,false));
            result(client().createCollection(CreateCollectionParam.newBuilder().withCollectionName(name).withFieldTypes(fields).withShardsNum(1).build()));
            result(client().createIndex(CreateIndexParam.newBuilder().withCollectionName(name).withFieldName("embedding").withIndexType(IndexType.HNSW).withMetricType(MetricType.IP).withExtraParam("{\"M\":16,\"efConstruction\":200}").withSyncMode(true).build()));
        }
        var schema=result(client().describeCollection(DescribeCollectionParam.newBuilder().withCollectionName(name).build())).getSchema();
        var vector=schema.getFieldsList().stream().filter(field->field.getName().equals("embedding")).findFirst().orElseThrow(()->new ApiException(409,"vector_schema_mismatch"));
        int stored=vector.getTypeParamsList().stream().filter(pair->pair.getKey().equals("dim")).mapToInt(pair->Integer.parseInt(pair.getValue())).findFirst().orElse(0);
        if(stored!=dimension || schema.getFieldsList().stream().noneMatch(field->field.getName().equals("id") && field.getIsPrimaryKey() && !field.getAutoID() && field.getDataType()==DataType.VarChar))throw new ApiException(409,"vector_schema_mismatch");
        result(client().loadCollection(LoadCollectionParam.newBuilder().withCollectionName(name).build()));initialized.put(name,dimension);
        }
    }
    List<Float> vector(JsonNode value){
        if(!value.isArray() || value.isEmpty() || value.size()>65536)throw new ApiException(422,"invalid_embedding");
        List<Float> values=new ArrayList<>();for(var item:value){float number=item.floatValue();if(!item.isNumber() || !Float.isFinite(number))throw new ApiException(422,"invalid_embedding");values.add(number);}return values;
    }
    Object upsert(String alias,JsonNode body){
        return upsertBuild(alias,body,null);
    }
    Object upsertBuild(String alias,JsonNode body,String build){
        JsonNode rows=body.path("rows");if(!rows.isArray() || rows.isEmpty() || rows.size()>256)throw new ApiException(422,"invalid_vector_batch");
        var vectors=new ArrayList<List<Float>>();var ids=new ArrayList<String>();var docs=new ArrayList<String>();var chunks=new ArrayList<String>();
        var indices=new ArrayList<Long>();var spaces=new ArrayList<String>();var types=new ArrayList<String>();var payloads=new ArrayList<String>();
        for(var row:rows){
            var vector=vector(row.path("embedding"));String doc=PersistenceService.id(Json.required(row,"doc_id",128)),chunk=Json.required(row,"chunk_id",256);
            String physical=build==null?doc:build;
            vectors.add(vector);docs.add(physical);chunks.add(chunk);ids.add(Json.hash(alias+":"+physical+":"+chunk));indices.add(row.path("chunk_index").asLong());
            spaces.add(Json.text(row,"space",""));types.add(Json.text(row,"doc_type",""));
            ObjectNode payload=row.deepCopy();payload.remove("embedding");String encoded=json.write(payload);
            if(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65535)throw new ApiException(413,"vector_metadata_too_large");payloads.add(encoded);
        }
        initialize(alias,vectors.getFirst().size());if(vectors.stream().anyMatch(v->v.size()!=vectors.getFirst().size()))throw new ApiException(422,"embedding_dimension_changed");
        List<InsertParam.Field> fields=List.of(new InsertParam.Field("id",ids),new InsertParam.Field("embedding",vectors),new InsertParam.Field("doc_id",docs),
            new InsertParam.Field("chunk_id",chunks),new InsertParam.Field("chunk_index",indices),new InsertParam.Field("space",spaces),new InsertParam.Field("doc_type",types),new InsertParam.Field("payload",payloads));
        result(client().upsert(UpsertParam.newBuilder().withCollectionName(collection(alias)).withFields(fields).build()));
        return Map.of("written",rows.size());
    }
    String expr(JsonNode filters,List<String> allowed){
        var clauses=new ArrayList<String>();clauses.add("doc_id in "+json.write(allowed));
        if(filters.has("chunk_ids"))clauses.add("chunk_id in "+json.write(Json.strings(filters.path("chunk_ids"),1000)));
        for(String key:List.of("space","doc_type"))if(filters.hasNonNull(key))clauses.add(key+" == "+json.write(Json.required(filters,key,256)));
        for(var iterator=filters.fieldNames();iterator.hasNext();)if(!Set.of("doc_ids","chunk_ids","space","doc_type").contains(iterator.next()))throw new ApiException(422,"invalid_vector_filter");
        return String.join(" and ",clauses);
    }
    Object search(String alias,JsonNode body,List<String> allowed){
        if(allowed.isEmpty())return Map.of("rows",List.of());
        var vector=vector(body.path("vector"));int top=body.path("top_k").asInt(5);if(top<1 || top>1000)throw new ApiException(422,"invalid_top_k");
        // Reads must not create a collection or mutate index state.
        String name=collection(alias);
        result(client().loadCollection(LoadCollectionParam.newBuilder().withCollectionName(name).build()));
        var response=result(client().search(SearchParam.newBuilder().withCollectionName(name).withVectorFieldName("embedding").withMetricType(MetricType.IP)
            .withVectors(List.of(vector)).withTopK(top).withExpr(expr(body.path("filters"),allowed)).withOutFields(List.of("payload"))
            .withParams("{\"ef\":"+Math.max(64,top)+"}").withConsistencyLevel(io.milvus.common.clientenum.ConsistencyLevelEnum.STRONG).build()));
        var wrapped=new SearchResultsWrapper(response.getResults());var rows=new ArrayList<JsonNode>();
        for(var hit:wrapped.getIDScore(0)){ObjectNode row=(ObjectNode)json.read(hit.get("payload").toString());row.put("score",hit.getScore());rows.add(row);}
        return Map.of("rows",rows);
    }
    Object delete(String alias,JsonNode body){
        var docs=Json.strings(body.path("doc_ids"),500);if(docs.isEmpty())return Map.of("deleted",0);
        var value=result(client().delete(DeleteParam.newBuilder().withCollectionName(collection(alias)).withExpr("doc_id in "+json.write(docs)).build()));return Map.of("deleted",value.getDeleteCnt());
    }
    Object export(String alias,long offset){
        if(offset<0 || offset>16000)throw new ApiException(422,"invalid_vector_offset");
        String name=collection(alias);result(client().loadCollection(LoadCollectionParam.newBuilder().withCollectionName(name).build()));
        var response=result(client().query(QueryParam.newBuilder().withCollectionName(name).withExpr("id != \"\"").withOutFields(List.of("payload","embedding","id"))
            .withLimit(500L).withOffset(offset).withConsistencyLevel(io.milvus.common.clientenum.ConsistencyLevelEnum.STRONG).build()));
        var rows=new ArrayList<JsonNode>();for(var record:new QueryResultsWrapper(response).getRowRecords()){
            ObjectNode row=(ObjectNode)json.read(record.get("payload").toString());row.set("embedding",json.node(record.get("embedding")));rows.add(row);
        }
        return Map.of("rows",rows);
    }
    void verifyBuild(String alias,String build,JsonNode expected){
        String name=collection(alias);
        var response=result(client().query(QueryParam.newBuilder().withCollectionName(name).withExpr("doc_id == "+json.write(build))
            .withOutFields(List.of("payload","embedding")).withLimit(16000L).withConsistencyLevel(io.milvus.common.clientenum.ConsistencyLevelEnum.STRONG).build()));
        var records=new QueryResultsWrapper(response).getRowRecords();
        if(records.size()!=expected.size())throw new ApiException(503,"build_not_visible");
        var byChunk=new HashMap<String,JsonNode>();for(var row:expected)if(byChunk.put(row.path("chunk_id").asText(),row)!=null)throw new ApiException(422,"duplicate_build_chunk");
        for(var row:records){
            var payload=json.read(row.get("payload").toString());var wanted=byChunk.remove(payload.path("chunk_id").asText());
            if(wanted==null)throw new ApiException(503,"build_verification_failed");
            var copy=(ObjectNode)wanted.deepCopy();copy.remove("embedding");
            if(!copy.equals(payload))throw new ApiException(503,"build_verification_failed");
            @SuppressWarnings("unchecked") var observed=(List<Number>)row.get("embedding");var values=vector(wanted.path("embedding"));
            if(observed.size()!=values.size())throw new ApiException(503,"build_verification_failed");
            for(int i=0;i<values.size();i++)if(Float.floatToIntBits(observed.get(i).floatValue())!=Float.floatToIntBits(values.get(i)))throw new ApiException(503,"build_verification_failed");
        }
    }
    @PreDestroy void close(){if(client!=null)client.close();}
}
