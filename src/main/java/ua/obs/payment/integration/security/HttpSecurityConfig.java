package ua.obs.payment.integration.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import ua.obs.payment.domain.PaymentProblem;
import ua.obs.payment.integration.PaymentAccess;

@Configuration(proxyBeanMethods = false)
public class HttpSecurityConfig {
    @Bean
    SecurityFilterChain paymentHttpChain(HttpSecurity http, PaymentAccess access) throws Exception {
        return http.csrf(csrf -> csrf.disable()).cors(cors -> cors.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable()).formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable()).logout(logout -> logout.disable())
                .headers(Customizer.withDefaults())
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers("/api/v1/payments", "/api/v1/payments/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> error(response, 401, "AUTHENTICATION_REQUIRED"))
                        .accessDeniedHandler((request, response, exception) -> error(response, 403, "ACCESS_DENIED")))
                .addFilterBefore(new BearerAccessFilter(access), AnonymousAuthenticationFilter.class).build();
    }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        if (status == 401) response.setHeader("WWW-Authenticate", "Bearer");
        // Auth/domain error codes are internal constants. Avoid embedding upstream messages.
        response.getWriter().write("{\"code\":\"" + code + "\"}");
    }

    private static final class BearerAccessFilter extends OncePerRequestFilter {
        private final PaymentAccess access;
        private BearerAccessFilter(PaymentAccess access) { this.access = access; }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String path = request.getServletPath();
            if (!path.equals("/api/v1/payments") && !path.startsWith("/api/v1/payments/")) {
                chain.doFilter(request, response);
                return;
            }
            response.setHeader("Cache-Control", "no-store");
            var headers = Collections.list(request.getHeaders("Authorization"));
            if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ")) {
                error(response, 401, "AUTHENTICATION_REQUIRED");
                return;
            }
            String token = headers.getFirst().substring(7);
            if (token.isBlank() || token.length() > 8192 || token.chars().anyMatch(Character::isWhitespace)) {
                error(response, 401, "INVALID_ACCESS_TOKEN");
                return;
            }
            try {
                var actor = access.authenticate(token, "rest");
                if (actor == null) throw new PaymentProblem(503, "INVALID_ACCESS_CONTEXT");
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of()));
                SecurityContextHolder.setContext(context);
            ua.obs.payment.audit.AuditHttpFailureFilter.capture(request,actor);
            } catch (PaymentProblem problem) {
                error(response, problem.httpStatus(), problem.code());
                return;
            } catch (RuntimeException exception) {
                error(response, 503, "AUTHENTICATION_UNAVAILABLE");
                return;
            }
            try { chain.doFilter(request, response); }
            finally { SecurityContextHolder.clearContext(); }
        }
    }
}
