package com.javaqa.backend;

import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
class SqlObservationConfiguration {
    @Bean
    @ConditionalOnProperty(name="javaqa.sql-observation.enabled",havingValue="true")
    static BeanPostProcessor observedDataSources(ObjectProvider<SqlTelemetry> telemetry){
        return new BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){
                return bean instanceof DataSource source && !(source instanceof ObservedDataSource)?new ObservedDataSource(source,telemetry.getObject()):bean;
            }
        };
    }
}
