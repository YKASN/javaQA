package com.javaqa.backend;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/** Request-local metadata only; async threads obtain fresh state and Session checks never use this memo. */
@Configuration(proxyBeanMethods=false)
class IdentityReadScopeConfiguration {
    @Bean FilterRegistrationBean<OncePerRequestFilter> identityReadScope(IdentityState identities){
        OncePerRequestFilter filter=new OncePerRequestFilter(){
            @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
                identities.beginRequest();try{chain.doFilter(request,response);}finally{identities.endRequest();}
            }
        };
        var registration=new FilterRegistrationBean<OncePerRequestFilter>(filter);registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER-3);return registration;
    }
}
