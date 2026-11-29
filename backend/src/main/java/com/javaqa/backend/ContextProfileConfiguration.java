package com.javaqa.backend;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import org.aopalliance.intercept.MethodInterceptor;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.session.SessionRepository;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/** Opt-in loopback performance instrumentation. Logs numbers and a random correlation ID, never values. */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name={"javaqa.context.diagnostics","javaqa.performance-test-enabled"},havingValue="true")
class ContextProfileConfiguration {
    @Bean static BeanPostProcessor profileSessionRepository(){
        return new BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){
                if(!(bean instanceof SessionRepository<?>))return bean;
                var proxy=new ProxyFactory(bean);proxy.setProxyTargetClass(true);
                proxy.addAdvice((MethodInterceptor) call->{
                    if(!ContextTrace.active() || !Set.of("findById","save","deleteById","createSession").contains(call.getMethod().getName()))return call.proceed();
                    String key=ContextTrace.phase()+".session_"+call.getMethod().getName();long start=System.nanoTime();
                    try{return call.proceed();}finally{ContextTrace.record(key,start);}
                });
                return proxy.getProxy();
            }
        };
    }
    @Bean FilterRegistrationBean<OncePerRequestFilter> contextProfileFilter(Json json,BackendProperties properties){
        if(!List.of("127.0.0.1","localhost","::1").contains(properties.bindHost()))throw new IllegalStateException("context_profile_requires_loopback");
        OncePerRequestFilter filter=new OncePerRequestFilter(){
            @Override protected boolean shouldNotFilter(HttpServletRequest request){return !request.getRequestURI().equals("/api/performance/context");}
            @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
                ContextTrace.begin();long start=System.nanoTime();
                try{chain.doFilter(request,response);}
                finally{
                    Long after=ContextTrace.afterStarted();if(after!=null)ContextTrace.record("http_after_controller",after);
                    var data=new LinkedHashMap<String,Object>();data.put("id",ContextTrace.id());data.put("status",response.getStatus());
                    data.put("total_ms",(System.nanoTime()-start)/1_000_000.0);data.put("stages_ms",ContextTrace.snapshot());data.put("counts",ContextTrace.counts());
                    LoggerFactory.getLogger("ContextProfile").info("CONTEXT_PROFILE {}",json.write(data));ContextTrace.clear();
                }
            }
        };
        var result=new FilterRegistrationBean<OncePerRequestFilter>(filter);result.setOrder(SessionRepositoryFilter.DEFAULT_ORDER-2);return result;
    }
}
