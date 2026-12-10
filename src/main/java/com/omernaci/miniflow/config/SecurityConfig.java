package com.omernaci.miniflow.config;

import com.omernaci.miniflow.api.SlackApprovalController;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.h2console.autoconfigure.H2ConsoleProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.security.autoconfigure.web.servlet.PathRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;
import org.springframework.security.web.authentication.AuthenticationFilter;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.util.Assert;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ADMIN = "ADMIN";
    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();
    private final HttpSessionSecurityContextRepository uiSessions = new HttpSessionSecurityContextRepository();

    @Bean
    PasswordEncoder passwordEncoder() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    InMemoryUserDetailsManager adminUser(MiniFlowSecurityProperties properties, PasswordEncoder encoder) {
        Assert.hasText(properties.adminUsername(), "Set MINIFLOW_ADMIN_USERNAME to a non-blank value");
        Assert.hasText(properties.adminPassword(), "Set MINIFLOW_ADMIN_PASSWORD to start MiniFlow");
        return new InMemoryUserDetailsManager(User.withUsername(properties.adminUsername())
                .password(encoder.encode(properties.adminPassword())).roles(ADMIN).build());
    }

    @Bean
    @Order(1)
    SecurityFilterChain integrations(HttpSecurity http, MiniFlowSecurityProperties properties) throws Exception {
        RequestMatcher api = PATHS.matcher("/api/**");
        RequestMatcher webhooks = PATHS.matcher("/webhook/**");
        RequestMatcher prometheus = EndpointRequest.to("prometheus");
        // Slack authenticates this callback with a signature over its raw request body.
        RequestMatcher slackApprovals = PATHS.matcher(HttpMethod.POST, SlackApprovalController.CALLBACK_PATH);
        RequestMatcher publicEndpoints = request -> slackApprovals.matches(request)
                || (properties.webhookPublic() && webhooks.matches(request))
                || (properties.prometheusPublic() && prometheus.matches(request));
        // The editor uses the form session and goes through the CSRF-protected browser chain.
        RequestMatcher apiClient = request -> api.matches(request)
                && (request.getHeader(HttpHeaders.AUTHORIZATION) != null || !uiSessions.containsContext(request));
        AuthenticationEntryPoint challenge = (request, response, exception) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"MiniFlow\"");
            response.setStatus(SC_UNAUTHORIZED);
        };
        AuthenticationFilter bearer = bearerAuthentication(properties, challenge);
        bearer.setRequestMatcher(new NegatedRequestMatcher(publicEndpoints));

        return http.securityMatcher(new OrRequestMatcher(apiClient, webhooks, prometheus, slackApprovals))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(challenge))
                .addFilterBefore(bearer, AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(publicEndpoints).permitAll()
                        .anyRequest().hasRole(ADMIN))
                .build();
    }

    @Bean
    SecurityFilterChain browser(HttpSecurity http, ObjectProvider<H2ConsoleProperties> h2Console) throws Exception {
        if (h2Console.getIfAvailable() != null) {
            http.csrf(csrf -> csrf.ignoringRequestMatchers(PathRequest.toH2Console()))
                    .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()));
        }
        return http.securityContext(context -> context.securityContextRepository(
                        new DelegatingSecurityContextRepository(new RequestAttributeSecurityContextRepository(), uiSessions)))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(PATHS.matcher("/css/**"), PATHS.matcher("/img/**"), PATHS.matcher("/js/**")).permitAll()
                        .anyRequest().hasRole(ADMIN))
                .formLogin(form -> form.loginPage("/login").permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/login?logout"))
                .build();
    }

    private AuthenticationFilter bearerAuthentication(MiniFlowSecurityProperties properties, AuthenticationEntryPoint challenge) {
        String secret = properties.apiToken();
        byte[] expected = secret.getBytes(StandardCharsets.UTF_8);
        AuthenticationManager authenticateToken = authentication -> {
            String token = (String) authentication.getCredentials();
            if (secret.isBlank() || !MessageDigest.isEqual(expected, token.getBytes(StandardCharsets.UTF_8))) {
                throw new BadCredentialsException("Invalid bearer token");
            }
            return UsernamePasswordAuthenticationToken.authenticated(properties.adminUsername(), null,
                    AuthorityUtils.createAuthorityList("ROLE_" + ADMIN));
        };
        AuthenticationFilter filter = new AuthenticationFilter(authenticateToken, request -> {
            String header = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
                return null;
            }
            return UsernamePasswordAuthenticationToken.unauthenticated(properties.adminUsername(),
                    header.substring(BEARER_PREFIX.length()));
        });
        filter.setFailureHandler(new AuthenticationEntryPointFailureHandler(challenge));
        filter.setSuccessHandler((request, response, authentication) -> { });
        return filter;
    }
}
