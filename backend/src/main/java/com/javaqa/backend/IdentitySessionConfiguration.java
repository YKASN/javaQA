package com.javaqa.backend;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.session.FlushMode;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisHttpSession;
import org.springframework.session.web.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
@ConditionalOnProperty(name="javaqa.identity-redis.sessions-enabled",havingValue="true")
@EnableRedisHttpSession(redisNamespace="${javaqa.identity-redis.namespace:javaqa:identity}:sessions",maxInactiveIntervalInSeconds=1800,flushMode=FlushMode.IMMEDIATE)
class IdentitySessionConfiguration {
    @Bean CookieSerializer identityCookieSerializer(BackendProperties properties){
        var cookie=new DefaultCookieSerializer();cookie.setCookieName("JAVAQA_SESSION");cookie.setCookiePath("/");
        cookie.setUseHttpOnlyCookie(true);cookie.setUseSecureCookie(properties.secureCookies());cookie.setSameSite("Lax");return cookie;
    }
    @Bean FilterRegistrationBean<OncePerRequestFilter> identityUnavailableFilter(){
        var filter=new OncePerRequestFilter(){
            @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
                try{chain.doFilter(request,response);}
                catch(ServletException | RuntimeException error){
                    if(!redisFailure(error))throw error;
                    if(response.isCommitted())throw error;
                    response.reset();response.setStatus(503);response.setContentType("application/json");
                    response.getWriter().write("{\"error\":\"identity_store_unavailable\"}");
                }
            }
        };
        var registration=new FilterRegistrationBean<OncePerRequestFilter>(filter);registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER-1);return registration;
    }
    @Bean FilterRegistrationBean<SessionRepositoryFilter<?>> identitySessionFilter(SessionRepositoryFilter<?> springSessionRepositoryFilter){
        var registration=new FilterRegistrationBean<SessionRepositoryFilter<?>>(springSessionRepositoryFilter);
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER);registration.setAsyncSupported(true);return registration;
    }
    static boolean redisFailure(Throwable error){
        for(Throwable cause=error;cause!=null;cause=cause.getCause()){
            String name=cause.getClass().getName();
            if(name.startsWith("org.springframework.data.redis.") || name.startsWith("io.lettuce.core."))return true;
        }
        return false;
    }
}
