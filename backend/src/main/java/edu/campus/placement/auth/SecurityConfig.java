package edu.campus.placement.auth;

import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import edu.campus.placement.common.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableMethodSecurity
@EnableResilientMethods(order=1000)
class SecurityConfig {
    static final String[] OPEN={"/api/auth/login","/api/auth/register/student","/api/auth/register/recruiter",
            "/api/auth/refresh","/api/auth/logout","/api/departments","/actuator/health","/actuator/health/**",
            "/v3/api-docs","/v3/api-docs/**","/swagger-ui/**","/swagger-ui.html"};
    @Bean ApplicationRunner bootstrap(AuthService auth,@Value("${ADMIN_EMAIL:}") String email,
                                      @Value("${ADMIN_PASSWORD:}") String password) {
        return args -> auth.bootstrap(email,password);
    }

    static void deny(ObjectMapper mapper,HttpServletRequest req,HttpServletResponse res,ApiFailure error) throws IOException {
        res.setStatus(error.status.value()); res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(res.getOutputStream(),ApiErrors.body(req,error,null));
    }

    @Bean org.springframework.web.cors.CorsConfigurationSource corsConfigurationSource(
            @Value("${CORS_ALLOWED_ORIGINS:}") List<String> origins) {
        var config=new org.springframework.web.cors.CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET","POST","PUT","PATCH","DELETE","OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization","Content-Type"));
        var source=new org.springframework.web.cors.UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**",config);
        return request -> {
            String path=request.getServletPath();
            if (path.equals("/api/auth/refresh") || path.equals("/api/auth/logout")) return null;
            return source.getCorsConfiguration(request);
        };
    }

    @Bean SecurityFilterChain security(HttpSecurity http, AccessTokens tokens, Accounts accounts,ObjectMapper mapper,
                                       @Value("${APP_ALLOWED_ORIGINS:http://localhost:5173,http://localhost:8081}") List<String> origins)
            throws Exception {
        var forbidden=new ApiFailure(HttpStatus.FORBIDDEN,"FORBIDDEN","Insufficient permissions");
        http.cors(org.springframework.security.config.Customizer.withDefaults()).csrf(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(c->c.disable()).exceptionHandling(e->e
                .authenticationEntryPoint((r,s,x)->deny(mapper,r,s,ApiFailure.unauthorized()))
                .accessDeniedHandler((r,s,x)->deny(mapper,r,s,forbidden)))
            .authorizeHttpRequests(a->a.requestMatchers(OPEN).permitAll()
                .requestMatchers(HttpMethod.GET,"/api/resumes/{id}/download").authenticated()
                .requestMatchers("/api/admin/**").hasRole("ADMIN").requestMatchers("/api/students/**").hasRole("STUDENT")
                .requestMatchers("/api/recruiters/**").hasRole("RECRUITER").requestMatchers("/api/drives").hasAnyRole("STUDENT","RECRUITER")
                .requestMatchers("/api/auth/me","/api/auth/change-password").authenticated().anyRequest().denyAll());
        http.addFilterBefore(new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
                    throws ServletException,IOException {
                String path=req.getServletPath();
                res.setHeader("X-Request-Id",ApiErrors.requestId(req));
                if (path.equals("/api/auth/refresh") || path.equals("/api/auth/logout")) {
                    String origin=req.getHeader("Origin");
                    if (origin==null || !origins.contains(origin)) {
                        deny(mapper,req,res,new ApiFailure(HttpStatus.FORBIDDEN,"ORIGIN_NOT_ALLOWED","Origin is not allowed")); return;
                    }
                } else if (Arrays.stream(OPEN).noneMatch(path::equals) && !path.startsWith("/swagger-ui/") && !path.startsWith("/v3/api-docs/")) {
                    String header=req.getHeader("Authorization");
                    if (header!=null && header.startsWith("Bearer ")) {
                        try {
                            var account=accounts.findById(tokens.subject(header.substring(7))).filter(a->a.active)
                                    .orElseThrow(ApiFailure::unauthorized);
                            if (path.startsWith("/api/resumes/")) {
                                req.setAttribute("resumeActor",account.id);
                                req.setAttribute("resumeRole",account.role.name());
                            }
                            if (account.mustChangePassword && !path.equals("/api/auth/me") && !path.equals("/api/auth/change-password"))
                                throw new ApiFailure(HttpStatus.FORBIDDEN,"PASSWORD_CHANGE_REQUIRED","Change the initial password first");
                            var auth=UsernamePasswordAuthenticationToken.authenticated(AuthService.User.of(account),null,
                                    List.of(new SimpleGrantedAuthority("ROLE_"+account.role.name())));
                            SecurityContextHolder.getContext().setAuthentication(auth);
                        } catch (ApiFailure error) { deny(mapper,req,res,error); return; }
                    }
                }
                chain.doFilter(req,res);
            }
        },UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
