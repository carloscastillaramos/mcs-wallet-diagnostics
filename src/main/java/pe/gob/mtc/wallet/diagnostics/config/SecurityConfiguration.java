package pe.gob.mtc.wallet.diagnostics.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {
    @Value("${mcs.diagnostics.cognito.enabled:false}")
    private boolean cognitoEnabled;
    @Value("${mcs.diagnostics.cognito.admin-client-ids:}")
    private String adminClientIds;
    @Value("${mcs.diagnostics.cognito.provider-client-id:}")
    private String providerClientId;

    private JwtAuthenticationConverter jwtScopes() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        JwtGrantedAuthoritiesConverter delegate = new JwtGrantedAuthoritiesConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            var authorities = new java.util.HashSet<GrantedAuthority>(delegate.convert(jwt));
            String raw = jwt.getClaimAsString("scope");
            if (raw == null) return authorities;
            for (String scope : raw.split("\\s+")) {
                if (scope.startsWith("mtc-wallet-diagnostics/")) {
                    String name = scope.substring("mtc-wallet-diagnostics/".length());
                    if (Set.of("diagnostics.device.sync", "diagnostics.read", "diagnostics.admin").contains(name)) {
                        authorities.add(new SimpleGrantedAuthority("SCOPE_" + name));
                    }
                }
            }
            return authorities;
        });
        return converter;
    }

    private Set<String> adminClients() {
        return Arrays.stream(adminClientIds.split(","))
            .map(String::trim).filter(s -> !s.isBlank()).collect(Collectors.toUnmodifiableSet());
    }


    @Bean
    @Order(1)
    SecurityFilterChain administrativeApi(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/api/v1/admin/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, context) -> {
                    var principal = authentication.get();
                    if (principal == null || !principal.isAuthenticated()) return new AuthorizationDecision(false);
                    if (!cognitoEnabled) return new AuthorizationDecision(true);
                    if (!(principal instanceof JwtAuthenticationToken jwt) || adminClients().isEmpty()) {
                        return new AuthorizationDecision(false);
                    }
                    return new AuthorizationDecision(adminClients().contains(jwt.getToken().getClaimAsString("client_id")));
                }))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> {
                    if (cognitoEnabled) jwt.jwtAuthenticationConverter(jwtScopes());
                }))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain providerSynchronization(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/v1/internal/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, context) -> {
                    var principal = authentication.get();
                    if (principal == null || !principal.isAuthenticated() ||
                        principal.getAuthorities().stream().noneMatch(a -> "SCOPE_diagnostics.device.sync".equals(a.getAuthority()))) {
                        return new AuthorizationDecision(false);
                    }
                    if (!cognitoEnabled) return new AuthorizationDecision(true);
                    return new AuthorizationDecision(principal instanceof JwtAuthenticationToken jwt &&
                        !providerClientId.isBlank() && providerClientId.equals(jwt.getToken().getClaimAsString("client_id")));
                }))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> {
                    if (cognitoEnabled) jwt.jwtAuthenticationConverter(jwtScopes());
                }))
                .build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain ingestionAndHealth(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/v1/diagnostics/batches").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/diagnostics/keys").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health",
                                "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .anyRequest().denyAll())
                .build();
    }
}
