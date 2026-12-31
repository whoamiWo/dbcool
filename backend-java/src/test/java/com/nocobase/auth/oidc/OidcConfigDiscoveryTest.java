package com.nocobase.auth.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

class OidcConfigDiscoveryTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startFakeDiscovery() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String[] issuerHolder = new String[1];
        server.createContext("/.well-known/openid-configuration", exchange -> {
            String issuer = issuerHolder[0];
            String body = """
                    {
                      "issuer": "%s",
                      "authorization_endpoint": "%s/authorize",
                      "token_endpoint": "%s/oauth/token",
                      "jwks_uri": "%s/jwks",
                      "userinfo_endpoint": "%s/userinfo",
                      "response_types_supported": ["code"],
                      "subject_types_supported": ["public"],
                      "id_token_signing_alg_values_supported": ["RS256"]
                    }
                    """.formatted(issuer, issuer, issuer, issuer, issuer);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        issuerHolder[0] = base;
        return base;
    }

    @Test
    void buildsCompleteClientRegistrationViaDiscovery() throws Exception {
        String issuer = startFakeDiscovery();
        OidcProperties props = new OidcProperties();
        props.setEnabled(true);
        props.setIssuerUri(issuer);
        props.setClientId("dbcool-test-client");
        props.setClientSecret("dbcool-test-secret");

        ClientRegistrationRepository repo = new OidcConfig().clientRegistrationRepository(props);
        ClientRegistration reg = repo.findByRegistrationId(OidcConfig.REGISTRATION_ID);
        assertThat(reg).isNotNull();
        assertThat(reg.getProviderDetails().getAuthorizationUri()).isEqualTo(issuer + "/authorize");
        assertThat(reg.getProviderDetails().getTokenUri()).isEqualTo(issuer + "/oauth/token");
        assertThat(reg.getProviderDetails().getJwkSetUri()).isEqualTo(issuer + "/jwks");
        assertThat(reg.getRedirectUri()).isEqualTo("{baseUrl}/login/oauth2/code/{registrationId}");
    }

    @Test
    void returnsEmptyRepositoryWhenDisabledOrIncomplete() {
        OidcProperties props = new OidcProperties();
        props.setEnabled(false);
        assertThat(new OidcConfig().clientRegistrationRepository(props)
                .findByRegistrationId(OidcConfig.REGISTRATION_ID)).isNull();

        props.setEnabled(true);
        props.setIssuerUri("http://127.0.0.1:1");
        props.setClientId("cid");
        // 缺 clientSecret：直接判未配置，不应发起网络 discovery
        assertThat(new OidcConfig().clientRegistrationRepository(props)
                .findByRegistrationId(OidcConfig.REGISTRATION_ID)).isNull();
    }

    @Test
    void defaultsSuccessRedirectToRelativeCallback() {
        OidcProperties props = new OidcProperties();
        assertThat(props.getSuccessRedirect()).isEqualTo("/oidc/callback");
        assertThat(props.getLoginPath()).isEqualTo("/oauth2/authorization/nocobase-oidc");
    }
}
