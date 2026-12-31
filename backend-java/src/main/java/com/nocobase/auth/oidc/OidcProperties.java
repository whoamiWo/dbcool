package com.nocobase.auth.oidc;

import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * PHASE10: OIDC 通用 SSO 配置（绑定 app.oidc）。
 *
 * <p>对接企业已有身份源：Keycloak / Azure AD / Okta / AD FS 等标准 OIDC 提供方。
 *
 * <p><b>缺省即禁用</b>：{@code enabled=false} 或未配齐 client-id/client-secret/issuer-uri 时不注册
 * ClientRegistration，也不启用 oauth2Login 过滤器链，不影响既有账密 / 钉钉 / 飞书登录链路。
 *
 * <p><b>重定向地址</b>：默认 {@code success-redirect=/oidc/callback}（同源相对路径，避免反代部署后跳到
 * localhost:5173）；如配置了固定 {@code redirect-uri}（如 {@code https://host:5443/login/oauth2/code/nocobase-oidc}），
 * 回调地址不依赖 Host 头推导。
 */
@ConfigurationProperties(prefix = "app.oidc")
public class OidcProperties {

    /** 是否启用 OIDC 登录。 */
    private boolean enabled = false;

    /** IdP 发现地址（issuer-uri），用于自动发现授权/令牌/JWKS 端点。 */
    private String issuerUri = "";

    /** 客户端 ID（由 IdP 颁发）。 */
    private String clientId = "";

    /** 客户端密钥（由 IdP 颁发；生产应由 KMS/密钥管理注入）。 */
    private String clientSecret = "";

    /** 申请的 scope，默认 openid,profile,email。 */
    private String scope = "openid,profile,email";

    /** 登录成功后重定向前端的地址（根相对路径或绝对 URL，拼接一次性 ?code=）。 */
    private String successRedirect = "/oidc/callback";

    /** 登录入口路径（前端跳转到此路径触发 IdP 授权）。 */
    private String loginPath = "/oauth2/authorization/nocobase-oidc";

    /** 可选固定 OAuth2 回调 URI；留空则按当前请求 scheme/host/port 推导。 */
    private String redirectUri = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getIssuerUri() {
        return issuerUri;
    }

    public void setIssuerUri(String issuerUri) {
        this.issuerUri = issuerUri;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }

    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public String getSuccessRedirect() {
        return successRedirect == null || successRedirect.isBlank() ? "/oidc/callback" : successRedirect;
    }

    public void setSuccessRedirect(String successRedirect) {
        this.successRedirect = successRedirect;
    }

    public String getLoginPath() {
        return loginPath == null || loginPath.isBlank() ? "/oauth2/authorization/nocobase-oidc" : loginPath;
    }

    public void setLoginPath(String loginPath) {
        this.loginPath = loginPath;
    }

    public String getRedirectUri() {
        return redirectUri;
    }

    public void setRedirectUri(String redirectUri) {
        this.redirectUri = redirectUri;
    }

    /** scope 字符串转列表（逗号分隔）。 */
    public List<String> scopeList() {
        if (scope == null || scope.isBlank()) {
            return List.of("openid", "profile", "email");
        }
        return Arrays.stream(scope.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /** 是否具备启用条件（开关打开且 issuer/client-id/client-secret 齐备）。 */
    public boolean isConfigured() {
        return enabled
                && issuerUri != null && !issuerUri.isBlank()
                && clientId != null && !clientId.isBlank()
                && clientSecret != null && !clientSecret.isBlank();
    }
}
