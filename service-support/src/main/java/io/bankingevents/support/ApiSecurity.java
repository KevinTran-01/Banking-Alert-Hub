package io.bankingevents.support;

import io.bankingevents.contracts.Signals;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.web.SecurityFilterChain;

@AutoConfiguration(before = SecurityAutoConfiguration.class)
@EnableWebSecurity
public class ApiSecurity {
    @Bean
    SecurityFilterChain access(HttpSecurity http, Environment env) throws Exception {
        // These endpoints authenticate exclusively via the Authorization header, never a cookie.
        http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/**"))
            .authorizeHttpRequests(auth -> auth
                // Let Spring render the original 400/404/409 instead of masking it with a second auth check.
                .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/api/v1/events", "/api/v1/events/**").hasAuthority("SCOPE_ingest")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/policies/*").hasAuthority("SCOPE_configure")
                .requestMatchers(HttpMethod.POST, "/api/v1/situations/*/acknowledge",
                        "/api/v1/situations/*/resolve").hasAuthority("SCOPE_operate")
                .requestMatchers(HttpMethod.GET, "/api/v1/policies", "/api/v1/situations",
                        "/api/v1/situations/**", "/api/v1/snapshot", "/actuator/prometheus")
                        .hasAuthority("SCOPE_read")
                .anyRequest().denyAll());

        if ("local".equals(env.getProperty("banking.events.auth.mode"))) {
            http.oauth2ResourceServer(o -> o.opaqueToken(t -> t.introspector(localTokens(env))));
        } else {
            String issuer = env.getRequiredProperty("banking.events.auth.issuer");
            String audience = env.getRequiredProperty("banking.events.auth.audience");
            var decoder = NimbusJwtDecoder.withIssuerLocation(issuer).build();
            decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(issuer),
                    new org.springframework.security.oauth2.jwt.JwtClaimValidator<List<String>>(
                            "aud", audiences -> audiences != null && audiences.contains(audience))));
            http.oauth2ResourceServer(o -> o.jwt(jwt -> jwt.decoder(decoder)));
        }
        return http.build();
    }

    // Explicitly enabled only in local Compose. Tokens are generated outside Git and never logged.
    static OpaqueTokenIntrospector localTokens(Environment env) {
        record Account(String subject, byte[] token, List<GrantedAuthority> permissions) {}
        List<Account> accounts = new ArrayList<>();
        var names = new ArrayList<>(List.of("operator", "admin"));
        Signals.banks().forEach(bank -> names.add("agent-" + bank));
        for (String name : names) {
            String secret = env.getProperty("banking.events.tokens." + name);
            if (secret == null) continue;
            if (secret.length() < 32) throw new IllegalArgumentException("Local token too short for " + name);
            String[] scopes = switch (name) {
                case "operator" -> new String[]{"read", "operate"};
                case "admin" -> new String[]{"read", "operate", "configure"};
                default -> new String[]{"ingest"};
            };
            List<GrantedAuthority> authorities = Arrays.stream(scopes)
                    .<GrantedAuthority>map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope)).toList();
            accounts.add(new Account(name, secret.getBytes(StandardCharsets.UTF_8), authorities));
        }
        return token -> {
            for (var account : accounts) {
                if (MessageDigest.isEqual(account.token(), token.getBytes(StandardCharsets.UTF_8))) {
                    return new DefaultOAuth2AuthenticatedPrincipal(account.subject(),
                            Map.of("sub", account.subject()), account.permissions());
                }
            }
            throw new BadOpaqueTokenException("Invalid access token");
        };
    }
}
