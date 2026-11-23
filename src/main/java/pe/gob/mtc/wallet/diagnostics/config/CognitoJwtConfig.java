package pe.gob.mtc.wallet.diagnostics.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Strict Cognito access-token mode. Does not require aud for OAuth client_credentials. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "mcs.diagnostics.cognito", name = "enabled", havingValue = "true")
public class CognitoJwtConfig {
    @Bean
    JwtDecoder cognitoJwtDecoder(@Value("${mcs.diagnostics.cognito.issuer-uri:}") String issuer) {
        if (issuer.isBlank() || !issuer.matches("https://cognito-idp\\.[A-Za-z0-9-]+\\.amazonaws\\.com(?:\\.cn)?/[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("Diagnostics Cognito issuer must be an HTTPS User Pool issuer");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(issuer + "/.well-known/jwks.json").build();
        OAuth2TokenValidator<Jwt> accessOnly = jwt ->
            "access".equals(jwt.getClaimAsString("token_use")) &&
                jwt.getClaimAsString("client_id") != null &&
                !jwt.getClaimAsString("client_id").isBlank()
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Access token required", null));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer), accessOnly));
        return decoder;
    }
}
