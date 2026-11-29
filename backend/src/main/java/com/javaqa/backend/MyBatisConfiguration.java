package com.javaqa.backend;

import java.util.Properties;
import org.apache.ibatis.mapping.*;
import org.springframework.context.annotation.*;

@Configuration
class MyBatisConfiguration {
    @Bean org.mybatis.spring.boot.autoconfigure.ConfigurationCustomizer caseInsensitiveRows(){return configuration->configuration.setObjectFactory(new org.apache.ibatis.reflection.factory.DefaultObjectFactory(){
        @Override @SuppressWarnings("unchecked") public <T> T create(Class<T> type){
            if(type==java.util.Map.class || type==java.util.HashMap.class)return (T)new org.springframework.util.LinkedCaseInsensitiveMap<>();
            return super.create(type);
        }
    });}
    @Bean DatabaseIdProvider databaseIdProvider(){
        var provider=new VendorDatabaseIdProvider();var vendors=new Properties();
        vendors.setProperty("H2","h2");vendors.setProperty("MySQL","mysql");provider.setProperties(vendors);return provider;
    }
}
