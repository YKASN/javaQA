package com.javaqa.backend;

import java.util.*;
import org.springframework.stereotype.Component;

/** Compatibility surface for existing repositories, executed entirely through MyBatis/Spring transactions. */
@Component
class MyBatisDatabase {
    private final SqlMapper mapper;
    private final IdentityState identities;
    MyBatisDatabase(SqlMapper mapper){this(mapper,null);}
    @org.springframework.beans.factory.annotation.Autowired
    MyBatisDatabase(SqlMapper mapper,IdentityState identities){this.mapper=mapper;this.identities=identities;}
    int update(String sql,Object... args){
        Runnable finish=identities==null?()->{}:identities.beforeWrite(sql,args);
        try{return mapper.execute(statement(sql,args));}finally{finish.run();}
    }
    List<Map<String,Object>> queryForList(String sql,Object... args){
        return ContextTrace.measure("sql_total",()->mapper.select(statement(sql,args)).stream().map(row->{
            Map<String,Object> normalized=new LinkedHashMap<>();
            row.forEach((key,value)->normalized.put(key.toLowerCase(Locale.ROOT),value));return normalized;
        }).toList());
    }
    @SuppressWarnings("unchecked")
    <T> T queryForObject(String sql,Class<T> type,Object... args){
        var rows=queryForList(sql,args);
        if(rows.size()!=1)throw new IllegalStateException("expected_one_sql_result");
        Object value=rows.getFirst().values().iterator().next();
        if(value==null)return null;
        if(type==Integer.class)return (T)Integer.valueOf(((Number)value).intValue());
        if(type==Long.class)return (T)Long.valueOf(((Number)value).longValue());
        return type.cast(value);
    }
    private SqlMapper.Statement statement(String sql,Object[] args){return new SqlMapper.Statement(sql,Arrays.asList(args));}
}
