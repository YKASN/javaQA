package com.javaqa.backend;

import java.util.*;
import org.apache.ibatis.annotations.*;

/** Internal statements only. All values are MyBatis bound parameters, never SQL interpolation. */
@Mapper
public interface SqlMapper {
    @SelectProvider(type=Statement.class, method="sql")
    @Options(useCache=false)
    List<Map<String,Object>> select(@Param("statement") Statement statement);

    @UpdateProvider(type=Statement.class, method="sql")
    int execute(@Param("statement") Statement statement);

    record Statement(String text, List<Object> values) {
        public static String sql(Map<String,Object> arguments) {
            var statement=(Statement)arguments.get("statement");
            var result=new StringBuilder();char quote=0;int parameter=0;
            for(int i=0;i<statement.text.length();i++) {
                char c=statement.text.charAt(i);
                if(c=='\'' || c=='"' || c=='`') {
                    if(quote==0)quote=c;
                    else if(quote==c) {
                        if(i+1<statement.text.length() && statement.text.charAt(i+1)==c){result.append(c).append(c);i++;continue;}
                        quote=0;
                    }
                }
                if(c=='?' && quote==0)result.append("#{statement.values[").append(parameter++).append("]}");
                else result.append(c);
            }
            if(parameter!=statement.values.size())throw new IllegalArgumentException("sql_parameter_count_mismatch");
            return result.toString();
        }
    }
}
