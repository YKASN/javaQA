package com.javaqa.backend;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class SecurityConfiguration {
    @Bean
    SecurityFilterChain security(HttpSecurity http, Store store, BackendProperties properties, ModelQuotaLedger ledger) throws Exception {
        if (properties.allowDevLogin() && !List.of("127.0.0.1", "localhost", "::1").contains(properties.bindHost()))
            throw new IllegalStateException("dev_login_requires_loopback_bind");
        CookieCsrfTokenRepository csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrf.setCookieName("csrf-token"); csrf.setHeaderName("x-csrf-token");
        csrf.setCookieCustomizer(cookie -> cookie.path("/").sameSite("Lax").secure(properties.secureCookies()));
        http.csrf(config -> config.csrfTokenRepository(csrf)
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers("/internal/**", "/api/auth/sso/login"))
            .authorizeHttpRequests(config -> config
                .requestMatchers("/health", "/ready", "/error", "/api/session", "/api/auth/dev-login", "/api/auth/sso/login").permitAll()
                .requestMatchers("/internal/**").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(config -> config
                .authenticationEntryPoint((req,res,error) -> failure(res,401,"authentication_required"))
                .accessDeniedHandler((req,res,error) -> failure(res,403,"forbidden_or_csrf_failed")))
            .addFilterBefore(new OncePerRequestFilter() {
                @Override protected boolean shouldNotFilterAsyncDispatch(){return false;}
                @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
                    if (request.getRequestURI().startsWith("/internal/")) {
                        String token = request.getHeader("X-Backend-Internal-Token");
                        if (properties.internalToken().length() < 32 || token == null || !Json.equal(properties.internalToken(), token)) {
                            failure(response,403,"internal_authentication_required"); return;
                        }
                    } else {
                        HttpSession session = request.getSession(false);
                        if (session != null && session.getAttribute("actorId") instanceof String actor) {
                            try {
                                var user = store.user(actor);
                                var authentication = UsernamePasswordAuthenticationToken.authenticated(actor, null,
                                    List.of(new SimpleGrantedAuthority("ROLE_" + store.str(user,"role"))));
                                SecurityContextHolder.getContext().setAuthentication(authentication);
                            } catch (ApiException error) {
                                session.invalidate(); SecurityContextHolder.clearContext();
                            }
                        }
                    }
                    chain.doFilter(request,response);
                }
            }, UsernamePasswordAuthenticationFilter.class)
            .addFilterAfter(new ModelIngressFilter(ledger),UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    private static void failure(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status); response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
