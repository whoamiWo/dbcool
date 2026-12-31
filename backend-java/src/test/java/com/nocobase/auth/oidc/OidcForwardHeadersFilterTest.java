package com.nocobase.auth.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class OidcForwardHeadersFilterTest {

    private HttpServletRequest wrap(MockHttpServletRequest req) {
        return OidcForwardHeadersFilter.wrapIfTrusted(req);
    }

    @Test
    void rewritesSchemeHostPortFromTrustedProxyForOidcPaths() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/nocobase-oidc");
        req.setRemoteAddr("172.18.0.4");
        req.setServerName("localhost");
        req.setServerPort(8080);
        req.setScheme("http");
        req.addHeader("X-Forwarded-Proto", "https");
        req.addHeader("X-Forwarded-Host", "192.168.3.14:5443");

        HttpServletRequest wrapped = wrap(req);
        assertThat(wrapped.getScheme()).isEqualTo("https");
        assertThat(wrapped.getServerName()).isEqualTo("192.168.3.14");
        assertThat(wrapped.getServerPort()).isEqualTo(5443);
        // Spring {baseUrl} 模板展开直接读 getRequestURL()，必须同样带正确 scheme/host/port
        assertThat(wrapped.getRequestURL().toString())
                .isEqualTo("https://192.168.3.14:5443/oauth2/authorization/nocobase-oidc");
        // 绝不改变 remoteAddr，保证 GlobalRateLimitFilter 限流维度不被伪造
        assertThat(wrapped.getRemoteAddr()).isEqualTo("172.18.0.4");
    }

    @Test
    void omitsDefaultHttpsPortFromRequestUrl() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/login/oauth2/code/nocobase-oidc");
        req.setRemoteAddr("127.0.0.1");
        req.setServerName("internal-java");
        req.setServerPort(8080);
        req.addHeader("X-Forwarded-Proto", "https");
        req.addHeader("X-Forwarded-Host", "sso.example.com");

        HttpServletRequest wrapped = wrap(req);
        assertThat(wrapped.getRequestURL().toString())
                .isEqualTo("https://sso.example.com/login/oauth2/code/nocobase-oidc");
    }

    @Test
    void infersDefaultHttpsPortWhenHostHasNoPort() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/nocobase-oidc");
        req.setRemoteAddr("127.0.0.1");
        req.setServerName("internal-java");
        req.setServerPort(8080);
        req.addHeader("X-Forwarded-Proto", "https");
        req.addHeader("X-Forwarded-Host", "sso.example.com");

        HttpServletRequest wrapped = wrap(req);
        assertThat(wrapped.getScheme()).isEqualTo("https");
        assertThat(wrapped.getServerName()).isEqualTo("sso.example.com");
        assertThat(wrapped.getServerPort()).isEqualTo(443);
    }

    @Test
    void ignoresHeadersFromUntrustedRemoteAddr() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/nocobase-oidc");
        req.setRemoteAddr("8.8.8.8");
        req.addHeader("X-Forwarded-Proto", "https");
        req.addHeader("X-Forwarded-Host", "evil.example.com");

        HttpServletRequest wrapped = wrap(req);
        assertThat(wrapped.getServerName()).isNotEqualTo("evil.example.com");
    }

    @Test
    void rejectsHostHeaderInjectionCharacters() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/oauth2/authorization/nocobase-oidc");
        req.setRemoteAddr("127.0.0.1");
        req.setServerName("safe.internal");
        req.setServerPort(8080);
        req.addHeader("X-Forwarded-Host", "evil.com/redirect?x=");

        HttpServletRequest wrapped = wrap(req);
        assertThat(wrapped.getServerName()).isEqualTo("safe.internal");
    }

    @Test
    void allPathsAreFilteredSoApiAndWebSocketCanVerifySameOrigin() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/oidc/exchange");
        OidcForwardHeadersFilter filter = new OidcForwardHeadersFilter();
        var m = OidcForwardHeadersFilter.class.getDeclaredMethod("shouldNotFilter", HttpServletRequest.class);
        m.setAccessible(true);
        assertThat(m.invoke(filter, req)).isEqualTo(false);

        MockHttpServletRequest ws = new MockHttpServletRequest("GET", "/ws/im/info");
        assertThat(m.invoke(filter, ws)).isEqualTo(false);

        MockHttpServletRequest callback = new MockHttpServletRequest("GET", "/login/oauth2/code/nocobase-oidc");
        assertThat(m.invoke(filter, callback)).isEqualTo(false);
    }

    @Test
    void trustedProxyHeadersMakeExternalSameOriginNonCors() {
        // 模拟 HTTPS :5443 反代到内部 HTTP :8080（nginx 传 Host $http_host 或 X-Forwarded-*）
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/oidc/exchange");
        req.setRemoteAddr("172.18.0.4");
        req.setScheme("http");
        req.setServerName("localhost");
        req.setServerPort(8080);
        req.addHeader("Host", "192.168.3.14:5443");
        req.addHeader("Origin", "https://192.168.3.14:5443");
        req.addHeader("X-Forwarded-Proto", "https");
        req.addHeader("X-Forwarded-Host", "192.168.3.14:5443");

        HttpServletRequest wrapped = wrap(req);
        assertThat(org.springframework.web.cors.CorsUtils.isCorsRequest(wrapped)).isFalse();

        // 非标准 HTTPS 端口但 Host 头自带端口、只给 X-Forwarded-Proto 的场景
        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/api/auth/login");
        req2.setRemoteAddr("172.18.0.4");
        req2.setScheme("http");
        req2.setServerName("localhost");
        req2.setServerPort(8080);
        req2.addHeader("Host", "192.168.3.14:5443");
        req2.addHeader("Origin", "https://192.168.3.14:5443");
        req2.addHeader("X-Forwarded-Proto", "https");
        HttpServletRequest wrapped2 = wrap(req2);
        assertThat(org.springframework.web.cors.CorsUtils.isCorsRequest(wrapped2)).isFalse();

        // 真正的跨站 Origin 仍必须被识别为 CORS
        req2.removeHeader("Origin");
        req2.addHeader("Origin", "https://evil.example.com");
        HttpServletRequest wrapped3 = wrap(req2);
        assertThat(org.springframework.web.cors.CorsUtils.isCorsRequest(wrapped3)).isTrue();
    }

    @Test
    void sendRedirectUsesExternalSchemeHostAndPort() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/login/oauth2/code/nocobase-oidc");
        req.setRemoteAddr("172.18.0.4");
        req.setScheme("http");
        req.setServerName("127.0.0.1");
        req.setServerPort(8080);
        req.setLocalPort(8080);
        req.addHeader("Host", "127.0.0.1:39443");
        req.addHeader("X-Forwarded-Proto", "https");
        req.addHeader("X-Forwarded-Host", "127.0.0.1:39443");

        OidcForwardHeadersFilter filter = new OidcForwardHeadersFilter();
        org.springframework.mock.web.MockHttpServletResponse body = new org.springframework.mock.web.MockHttpServletResponse();
        filter.doFilter(req, body, (rq, rs) -> ((jakarta.servlet.http.HttpServletResponse) rs).sendRedirect("/oidc/callback?code=abc"));
        org.assertj.core.api.Assertions.assertThat(body.getRedirectedUrl()).isEqualTo("https://127.0.0.1:39443/oidc/callback?code=abc");

        org.springframework.mock.web.MockHttpServletResponse body2 = new org.springframework.mock.web.MockHttpServletResponse();
        filter.doFilter(req, body2, (rq, rs) -> ((jakarta.servlet.http.HttpServletResponse) rs).sendRedirect("https://idp.example.com/logout"));
        org.assertj.core.api.Assertions.assertThat(body2.getRedirectedUrl()).isEqualTo("https://idp.example.com/logout");

        org.springframework.mock.web.MockHttpServletResponse body3 = new org.springframework.mock.web.MockHttpServletResponse();
        filter.doFilter(req, body3, (rq, rs) -> ((jakarta.servlet.http.HttpServletResponse) rs).sendRedirect("http://127.0.0.1:8080/oauth2/authorization/nocobase-oidc"));
        org.assertj.core.api.Assertions.assertThat(body3.getRedirectedUrl()).isEqualTo("https://127.0.0.1:39443/oauth2/authorization/nocobase-oidc");
    }
}
