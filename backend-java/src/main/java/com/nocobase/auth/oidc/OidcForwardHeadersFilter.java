package com.nocobase.auth.oidc;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 在受信反代（nginx）之后按 {@code X-Forwarded-Proto/Host/Port} 还原外部 scheme / host / port。
 *
 * <p>背景一（OIDC）：部署在 {@code https://192.168.x.x:5443} 这类非默认端口时，Spring Security 默认用
 * {@code request.getScheme()/getServerName()/getServerPort()} 拼 {@code {baseUrl}} 形式的
 * {@code redirect_uri}，会得到 {@code http://192.168.x.x/login/oauth2/code/...}（丢端口且 scheme 错），
 * 与 IdP 注册值不符。
 *
 * <p>背景二（同源 CORS / WebSocket）：Spring {@code CorsUtils.isCorsRequest} 与
 * {@code WebUtils.isSameOrigin} 直接用 {@code getScheme()/getServerName()/getServerPort()} 与
 * 浏览器 {@code Origin} 头比对。若 nginx 传了不带端口的 {@code Host $host} 且后端不知道外部 HTTPS
 * scheme，则同源请求（如 {@code Origin: https://192.168.3.14:5443}）会被误判为跨域并在 CORS 阶段
 * 直接 403 {@code Invalid CORS request}（即使路径在白名单内也救不了非预检请求）。本 Filter 在受信
 * 内网代理转发时统一还原 scheme/host/port，使同源请求被 Spring 原生识别为同源（非 CORS）放行。
 *
 * <p><b>刻意不使用</b> Spring Boot 的 {@code forward-headers-strategy: framework}：它会消费
 * {@code X-Forwarded-For} 并把 {@code getRemoteAddr()} 改为不可信客户端 IP，破坏
 * {@code GlobalRateLimitFilter} 与 {@code AuditService} 基于可信反代跳数的 IP 判断。
 * 本 Filter：
 * <ul>
 *   <li>对所有路径生效，但只在没有 {@code X-Forwarded-*}/{@code Host} 可用时不做包装；</li>
 *   <li>只有直连对端是受信内网/本机代理时才采信 {@code X-Forwarded-Proto/Host/Port} 或代理改写的 {@code Host}；</li>
 *   <li>严格校验头值白名单（防 CRLF/Host 注入），只覆盖 scheme/serverName/serverPort/requestURL，绝不改 remoteAddr。</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class OidcForwardHeadersFilter extends OncePerRequestFilter {

    private static final Pattern HOST_RE = Pattern.compile("^[A-Za-z0-9.\\-\\[\\]:]+$");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 不跳过任何路径：/api/**、/ws/** 同样需要外部 scheme/host/port 判定同源 CORS 与 WebSocket Origin
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        HttpServletRequest wrappedRequest = wrapIfTrusted(request);
        if (wrappedRequest == request) {
            filterChain.doFilter(request, response);
            return;
        }
        // Tomcat 的 response.sendRedirect("/oidc/callback?...") 拼绝对 Location 时读取的是底层原生
        // request.connector 的 scheme/port（不受 HttpServletRequestWrapper.getScheme() 影响），
        // 在 HTTPS 反代后会生成 http://host:8080/... 导致跳转失败。此处显式用还原后的外部 origin
        // 规范化相对重定向，同时保留 Spring redirect 编码语义（encodeRedirectURL）。
        filterChain.doFilter(wrappedRequest, new HttpServletResponseWrapper(response) {
            @Override
            public void sendRedirect(String location) throws IOException {
                super.sendRedirect(encodeRedirectURL(rewriteRelativeLocation(location)));
            }

            private String rewriteRelativeLocation(String location) {
                if (location == null || location.isBlank()) {
                    return location;
                }
                if (location.startsWith("/") && !location.startsWith("//")) {
                    return externalOrigin(wrappedRequest) + location;
                }
                if (location.startsWith("http://") || location.startsWith("https://")) {
                    // 若下游用容器内部连接器 scheme/port 生成了本机绝对 URL（Tomcat 拼绝对 Location 用 localPort），替换为外部 origin
                    try {
                        java.net.URI uri = java.net.URI.create(location);
                        int uriPort = uri.getPort();
                        int externalPort = wrappedRequest.getServerPort();
                        boolean hitsThisContainer = uriPort == request.getLocalPort()
                                || uriPort == request.getServerPort()
                                || uriPort == externalPort
                                || ("http".equalsIgnoreCase(uri.getScheme()) && uriPort == -1 && externalPort == 80 && "https".equalsIgnoreCase(wrappedRequest.getScheme()));
                        if (uri.getHost() != null && uri.getHost().equalsIgnoreCase(wrappedRequest.getServerName())
                                && (hitsThisContainer || uriPort == -1 || uriPort == 80 || uriPort == 443)
                                && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                            String pathAndQuery = (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
                            return externalOrigin(wrappedRequest) + pathAndQuery;
                        }
                    } catch (IllegalArgumentException ignored) {
                        // 非标准 URI 保持原样交由容器处理
                    }
                }
                return location;
            }
        });
    }

    private static String externalOrigin(HttpServletRequest request) {
        String scheme = request.getScheme();
        int port = request.getServerPort();
        StringBuilder sb = new StringBuilder(scheme).append("://").append(request.getServerName());
        boolean defaultPort = ("http".equalsIgnoreCase(scheme) && port == 80)
                || ("https".equalsIgnoreCase(scheme) && port == 443);
        if (!defaultPort) {
            sb.append(':').append(port);
        }
        return sb.toString();
    }

    static HttpServletRequest wrapIfTrusted(HttpServletRequest request) {
        if (!isInternalProxy(request.getRemoteAddr())) {
            return request;
        }
        String proto = firstValue(request.getHeader("X-Forwarded-Proto"));
        if (proto == null) {
            proto = request.getHeader("X-Forwarded-Ssl") != null
                    && "on".equalsIgnoreCase(request.getHeader("X-Forwarded-Ssl").trim()) ? "https" : null;
        }
        String hostHeader = firstValue(request.getHeader("X-Forwarded-Host"));
        if (hostHeader == null) {
            hostHeader = firstValue(request.getHeader("X-Forwarded-Server"));
        }
        String portHeader = firstValue(request.getHeader("X-Forwarded-Port"));
        // 若 nginx 传了 Host $http_host（含外部非默认端口）但未显式给 X-Forwarded-Port，从 Host 头解析端口
        String rawHost = request.getHeader("Host");
        Integer hostPort = null;
        if (rawHost != null && !rawHost.isBlank()) {
            String trimmed = rawHost.trim();
            if (HOST_RE.matcher(trimmed).matches()) {
                int colon = lastColonOutsideBracket(trimmed);
                if (colon > 0 && colon < trimmed.length() - 1) {
                    hostPort = parsePort(trimmed.substring(colon + 1));
                }
            }
        }
        if (!isValidProto(proto) && hostHeader == null && portHeader == null && hostPort == null) {
            return request;
        }

        String scheme = isValidProto(proto) ? proto.toLowerCase(Locale.ROOT) : request.getScheme();
        String host = hostHeader;
        Integer explicitPort = parsePort(portHeader);
        if (host != null) {
            int colon = lastColonOutsideBracket(host);
            if (colon > 0 && colon < host.length() - 1) {
                Integer fromHost = parsePort(host.substring(colon + 1));
                if (fromHost != null) {
                    explicitPort = explicitPort != null ? explicitPort : fromHost;
                    host = host.substring(0, colon);
                }
            } else if (colon > 0 && colon == host.length() - 1) {
                host = host.substring(0, colon);
            }
            if (host.startsWith("[") && host.endsWith("]")) {
                // 保留 IPv6 字面量方括号形式（getServerName 返回 [..] 供 URL 使用）
            } else if (!HOST_RE.matcher(host).matches()) {
                return request;
            }
        }

        String finalHost = host != null ? host : request.getServerName();
        int finalPort;
        if (explicitPort != null) {
            finalPort = explicitPort;
        } else if (hostHeader != null) {
            // X-Forwarded-Host 未带端口 → 按外部 scheme 默认端口
            finalPort = "https".equalsIgnoreCase(scheme) ? 443 : 80;
        } else if (hostPort != null) {
            // Host 头自带端口（如 Host $http_host）且未给 X-Forwarded-Port → 使用 Host 端口
            finalPort = hostPort;
        } else {
            finalPort = "https".equalsIgnoreCase(scheme) ? 443 : 80;
        }
        final int port = finalPort;
        final String s = scheme;
        final String h = finalHost;

        return new HttpServletRequestWrapper(request) {
            @Override
            public String getScheme() {
                return s;
            }

            @Override
            public String getServerName() {
                return h;
            }

            @Override
            public int getServerPort() {
                return port;
            }

            @Override
            public StringBuffer getRequestURL() {
                StringBuilder url = new StringBuilder(s).append("://").append(h);
                boolean defaultPort = ("http".equalsIgnoreCase(s) && port == 80)
                        || ("https".equalsIgnoreCase(s) && port == 443);
                if (!defaultPort) {
                    url.append(':').append(port);
                }
                url.append(getRequestURI());
                return new StringBuffer(url);
            }
        };
    }

    private static String firstValue(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String v = header.split(",")[0].trim();
        return v.isEmpty() ? null : v;
    }

    private static boolean isValidProto(String p) {
        return p != null && ("http".equalsIgnoreCase(p.trim()) || "https".equalsIgnoreCase(p.trim()));
    }

    private static Integer parsePort(String s) {
        if (s == null) {
            return null;
        }
        try {
            int p = Integer.parseInt(s.trim());
            return p > 0 && p <= 65535 ? p : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int lastColonOutsideBracket(String host) {
        int close = host.lastIndexOf(']');
        int colon = host.lastIndexOf(':');
        return colon > close ? colon : -1;
    }

    private static boolean isInternalProxy(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        return "127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip)
                || ip.startsWith("10.") || ip.startsWith("192.168.")
                || ip.startsWith("169.254.")
                || ip.matches("^172\\.(1[6-9]|2[0-9]|3[01])\\..*")
                || ip.startsWith("fd") || ip.startsWith("fc");
    }
}
