package pe.gob.mtc.wallet.diagnostics.config;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.util.ReflectionTestUtils;
import pe.gob.mtc.wallet.diagnostics.security.ProviderServiceIdentity;
import static org.junit.jupiter.api.Assertions.*;

/** Contratos de scopes/cliente técnico sin emisión de tokens Cognito ni red. */
class CognitoAuthorizationContractTest {
    private final SecurityConfiguration config = new SecurityConfiguration();

    @Test
    void mapsKnownCognitoResourceServerScopesToInternalAuthorities() {
        var admin = converter().convert(jwt("admin-client-qa", "mtc-wallet-diagnostics/diagnostics.admin"));
        assertNotNull(admin);
        assertTrue(admin.getAuthorities().stream().anyMatch(a ->
            "SCOPE_diagnostics.admin".equals(a.getAuthority())));
        assertFalse(admin.getAuthorities().stream().anyMatch(a ->
            "SCOPE_diagnostics.device.sync".equals(a.getAuthority())));

        var reader = converter().convert(jwt("reader-client-qa", "mtc-wallet-diagnostics/diagnostics.read"));
        assertNotNull(reader);
        assertTrue(reader.getAuthorities().stream().anyMatch(a ->
            "SCOPE_diagnostics.read".equals(a.getAuthority())));
    }

    @Test
    void rejectsUnknownOrCrossServiceScopeMapping() {
        var auth = converter().convert(jwt("admin-client-qa",
            "mtc-wallet-provider/wallet.admin mtc-wallet-diagnostics/unknown"));
        assertNotNull(auth);
        assertFalse(auth.getAuthorities().stream().anyMatch(a ->
            "SCOPE_diagnostics.admin".equals(a.getAuthority())));
        assertFalse(auth.getAuthorities().stream().anyMatch(a ->
            "SCOPE_diagnostics.read".equals(a.getAuthority())));
    }

    @Test
    void providerServiceIdentityRejectsOtherClientsEvenIfSyncScopeExists() {
        var identity = new ProviderServiceIdentity("provider-m2m-qa");
        var valid = converter().convert(jwt("provider-m2m-qa", "mtc-wallet-diagnostics/diagnostics.device.sync"));
        assertNotNull(valid);
        assertTrue(valid.getAuthorities().stream().anyMatch(a ->
            "SCOPE_diagnostics.device.sync".equals(a.getAuthority())));
        assertTrue(identity.allowed(valid));

        var unexpected = converter().convert(jwt("admin-client-qa", "mtc-wallet-diagnostics/diagnostics.device.sync"));
        assertNotNull(unexpected);
        assertFalse(identity.allowed(unexpected));
        assertFalse(new ProviderServiceIdentity("").allowed(valid));
    }

    @Test
    void invalidCognitoIssuerFailsClosedBeforeNetworkAccess() {
        var cognito = new CognitoJwtConfig();
        assertThrows(IllegalStateException.class,
            () -> cognito.cognitoJwtDecoder("https://example.org/anything"));
        assertThrows(IllegalStateException.class,
            () -> cognito.cognitoJwtDecoder("http://cognito-idp.us-east-1.amazonaws.com/us-east-1_qa"));
        assertThrows(IllegalStateException.class,
            () -> cognito.cognitoJwtDecoder(""));
    }

    private JwtAuthenticationConverter converter() {
        JwtAuthenticationConverter converter = ReflectionTestUtils.invokeMethod(config, "jwtScopes");
        assertNotNull(converter);
        return converter;
    }

    private static Jwt jwt(String clientId, String scope) {
        return Jwt.withTokenValue("synthetic-not-signed")
            .header("alg", "RS256")
            .issuedAt(Instant.parse("2026-11-24T00:00:00Z"))
            .expiresAt(Instant.parse("2026-11-24T01:00:00Z"))
            .claim("iss", "https://cognito-idp.us-east-1.amazonaws.com/us-east-1_qa")
            .claim("token_use", "access")
            .claim("client_id", clientId)
            .claim("scope", scope)
            .build();
    }
}
