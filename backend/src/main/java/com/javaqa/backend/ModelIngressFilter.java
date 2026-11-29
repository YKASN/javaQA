package com.javaqa.backend;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Runs after session authentication and CSRF, before expensive request orchestration. */
class ModelIngressFilter extends OncePerRequestFilter {
    private final ModelQuotaLedger ledger;
    ModelIngressFilter(ModelQuotaLedger ledger){this.ledger=ledger;}
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
        String path=req.getRequestURI();
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if("POST".equals(req.getMethod()) && auth!=null && auth.isAuthenticated()
            && (Set.of("/api/chats/temp-ask","/api/performance/ask").contains(path) || path.matches("/api/chats/[^/]+") && !path.equals("/api/chats/save-standalone"))){
            try{ledger.ingress(auth.getName(),path.equals("/api/performance/ask")?"performance":"chat");}
            catch(ModelGuardException error){res.setStatus(error.status);res.setContentType("application/json");res.setHeader("Retry-After",""+error.retryAfterSeconds);
                res.getWriter().write("{\"code\":\""+error.getMessage()+"\",\"message\":\""+error.getMessage()+"\"}");return;}
        }
        chain.doFilter(req,res);
    }
}
