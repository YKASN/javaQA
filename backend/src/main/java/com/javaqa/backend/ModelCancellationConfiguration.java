package com.javaqa.backend;

import jakarta.servlet.http.*;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.*;

@Configuration
class ModelCancellationConfiguration {
    @Bean ServletListenerRegistrationBean<HttpSessionListener> modelSessionCancellation(ExecutionRegistry executions){
        return new ServletListenerRegistrationBean<>(new HttpSessionListener(){
            @Override public void sessionDestroyed(HttpSessionEvent event){executions.cancelSession(event.getSession());}
        });
    }
}
