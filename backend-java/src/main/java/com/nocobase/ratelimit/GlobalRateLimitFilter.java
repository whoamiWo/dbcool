package com.nocobase.ratelimit;

import com.nocobase.quota.TenantQuotaService;
import com.nocobase.tenant.TenantRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.regex.Pattern;

@Component
@ConditionalOnBean(GlobalRateLimiter.class)
public class GlobalRateLimitFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(GlobalRateLimitFilter.class);

    private final GlobalRateLimiter rateLimiter;
    private final GlobalRateLimitProperties properties;
    private final TenantQuotaService tenantQuotaService;
    private final TenantRepository tenantRepository;

    private static final Pattern LOGIN_PATTERN = Pattern.compile("^/api/auth/login$");
    private static final Pattern IM_SEND_PATTERN = Pattern.compile("^/api/im/messages$");
    private static final Pattern UPLOAD_PATTERN = Pattern.compile("^/api/upload$");

    /**
     * PHASE99 T2: 第三方回调入站端点（匿名放行，必须限流）。
     *
     * <p>匹配 /api/{slack|dingtalk|feishu|wecom|mattermost}/events 与
     * /api/dingtalk/approval-callback 等回调。这些端点对外暴露后无任何保护，
     * 任何人拿到地址即可打爆服务。
     */
    private static final Pattern INBOUND_PATTERN = Pattern.compile(
            "^/api/(slack|dingtalk|feishu|wecom|mattermost)/(events|approval-callback)$");

    public GlobalRateLimitFilter(GlobalRateLimiter rateLimiter, GlobalRateLimitProperties properties,
                                  TenantQuotaService tenantQuotaService, TenantRepository tenantRepository) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.tenantQuotaService = tenantQuotaService;
        this.tenantRepository = tenantRepository;
    }

    private String extractTenantId(HttpServletRequest request) {
        Object principal = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication() != null
                ? org.springframework.security.core.context.SecurityContextHolder
                        .getContext().getAuthentication().getPrincipal()
                : null;
        if (principal instanceof com.nocobase.auth.JwtAuthFilter.AuthenticatedUser user) {
            return user.tenantId();
        }
        return null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = (String) request.getAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE);
        if (path == null) {
            path = request.getRequestURI();
        }

        // 注：租户 API 配额**不在这里检查**。
        // 本过滤器注册在 JwtAuthFilter 之前，此刻 SecurityContext 为空，
        // extractTenantId() 恒返回 null —— 放在这里等于永不执行（PHASE92 实测：
        // 压测 109301 个请求，配额拦截数为 0）。
        // 已移到 TenantQuotaFilter（注册在 JwtAuthFilter 之后）执行。

        int limit;
        int windowSeconds;
        String key;

        // Wave4 待办池 #8：API Key 维度限流 —— 带 X-Api-Key 的机器调用按 key 隔离
        //（此前该类请求不匹配任何维度 → 完全不限流，单把 key 可打爆服务）。
        // 限流 key 用 key 的 SHA-256 前 12 位，明文不进日志/内存记录。
        String apiKeyHeader = request.getHeader(com.nocobase.apikey.ApiKeyFilter.HEADER_NAME);
        if (apiKeyHeader != null && !apiKeyHeader.isBlank()) {
            limit = properties.getApiKey().getLimit();
            windowSeconds = properties.getApiKey().getWindowSeconds();
            key = "apikey:" + shortHash(apiKeyHeader) + ":" + path;
        } else if (LOGIN_PATTERN.matcher(path).matches()) {
            limit = properties.getLogin().getLimit();
            windowSeconds = properties.getLogin().getWindowSeconds();
            // 登录请求尚无认证主体，只能按真实客户端 IP 隔离；暴力破解由单账号失败锁定兜底
            key = buildKey(request, path);
        } else if (IM_SEND_PATTERN.matcher(path).matches() && "POST".equals(request.getMethod())) {
            limit = properties.getIm().getLimit();
            windowSeconds = properties.getIm().getWindowSeconds();
            key = buildKey(request, path);
        } else if (UPLOAD_PATTERN.matcher(path).matches() && "POST".equals(request.getMethod())) {
            // 存储配额同样不在这里检查（原因同 API 配额：此刻拿不到 tenantId），
            // 已移到 TenantQuotaFilter。
            limit = properties.getFileUpload().getLimit();
            windowSeconds = properties.getFileUpload().getWindowSeconds();
            key = buildKey(request, path);
        } else {
            // PHASE99 T2: 第三方回调入站限流（匿名放行端点）。
            // 维度：来源 IP + provider（取路径里的 provider 段），
            // 避免同一 IP 打多个 provider 时互相挤兑，也让"某 provider 被恶意刷"可单独定位。
            var inboundMatcher = INBOUND_PATTERN.matcher(path);
            if (inboundMatcher.matches()) {
                String provider = inboundMatcher.group(1);
                limit = properties.getInbound().getLimit();
                windowSeconds = properties.getInbound().getWindowSeconds();
                key = "inbound:" + clientIp(request) + ":" + provider;
            } else {
                filterChain.doFilter(request, response);
                return;
            }
        }

        if (!rateLimiter.allowRequest(key, limit, windowSeconds)) {
            log.warn("[ratelimit] 触发限流 key={} path={} limit={}/{}", key, path, limit, windowSeconds);
            response.setStatus(429);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":429,\"message\":\"请求过于频繁，请稍后再试\",\"data\":null}");
            return;
        }

        log.debug("[ratelimit] 限流检查通过 key={} path={} remaining={}", key, path, getRemaining(key, limit, windowSeconds));
        filterChain.doFilter(request, response);
    }

    private String buildKey(HttpServletRequest request, String path) {
        String ip = clientIp(request);
        String userId = extractUserId(request);
        if (userId != null && !userId.isBlank()) {
            return "user:" + userId + ":" + path;
        }
        return "ip:" + ip + ":" + path;
    }

    /**
     * 解析限流用的客户端 IP。
     *
     * <p>生产部署经 nginx 反代（compose 的 Java 端口只绑 127.0.0.1），
     * {@code getRemoteAddr()} 恒为 nginx 容器 IP：登录限流 5 次/300s 就会对
     * 所有人共享 —— 一个攻击者 5 次失败把全体用户锁在门外。
     *
     * <p>当且仅当对端地址是私网/回环（即确实走了内部反代）时，取
     * {@code X-Forwarded-For} 的<b>最后一个</b>条目 —— nginx 使用
     * {@code $proxy_add_x_forwarded_for} 把真实客户端追加在末尾，前面的条目
     * 是客户端可伪造的。直连请求不信任该头，防伪造。
     */
    static String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        String xff = request.getHeader("X-Forwarded-For");
        if (xff == null || xff.isBlank() || !isInternalProxy(remote)) {
            return remote;
        }
        String[] hops = xff.split(",");
        String last = hops[hops.length - 1].trim();
        return last.isEmpty() ? remote : last;
    }

    private static boolean isInternalProxy(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        return "127.0.0.1".equals(ip) || "::1".equals(ip) || "localhost".equals(ip)
                || ip.startsWith("10.") || ip.startsWith("192.168.")
                || ip.startsWith("169.254.")
                || ip.matches("^172\\.(1[6-9]|2[0-9]|3[01])\\..*");
    }


    private String extractUserId(HttpServletRequest request) {
        Object principal = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication() != null
                ? org.springframework.security.core.context.SecurityContextHolder
                        .getContext().getAuthentication().getPrincipal()
                : null;
        if (principal instanceof com.nocobase.auth.JwtAuthFilter.AuthenticatedUser user) {
            return user.userId().toString();
        }
        return null;
    }

    /** API Key 限流 key 用哈希前 12 位，避免明文密钥进入日志/内存记录。 */
    static String shortHash(String apiKey) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(apiKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", digest[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return "unknown";
        }
    }

    private int getRemaining(String key, int limit, int windowSeconds) {
        // Simplified: just return 0 for now
        return 0;
    }
}