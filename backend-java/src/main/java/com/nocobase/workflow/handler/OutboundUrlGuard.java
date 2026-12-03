package com.nocobase.workflow.handler;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 出站请求目标校验：阻断指向本机、私网、链路本地（含云元数据 169.254.169.254）的地址。
 *
 * <p>工作流 HTTP 节点由租户内任意已登录用户配置目标 URL，若不校验，后端就成了打内网的跳板。
 * 企业内网集成需要访问私网时，由运维在 {@code app.outbound.allow-private-hosts}
 * 显式列出主机名（逗号分隔，{@code *} 表示全部放行）。
 *
 * <p>已知局限：域名解析发生在校验与请求两次，存在 DNS rebinding 窗口；
 * 且不约束 HTTP 重定向。彻底封堵需要自定义 socket 工厂与重定向策略，超出单点修复范围。
 */
public final class OutboundUrlGuard {

    private static final Logger log = LoggerFactory.getLogger(OutboundUrlGuard.class);
    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    private OutboundUrlGuard() {
    }

    /**
     * 校验 URL 是否允许出站。
     *
     * @throws IllegalArgumentException 目标不被允许时抛出，调用方应中止请求
     */
    public static void ensureAllowed(String url, String allowPrivateHosts) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("url is blank");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("malformed url: " + url, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !ALLOWED_SCHEMES.contains(scheme.toLowerCase())) {
            throw new IllegalArgumentException("scheme not allowed: " + scheme);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("url has no host: " + url);
        }
        if (isExempt(host, allowPrivateHosts)) {
            return;
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            // 解析不了就发不出请求；放行以免 DNS 不可用的环境整体失效。
            log.debug("[outbound-guard] host unresolvable, deferring to request failure: {}", host);
            return;
        }
        for (InetAddress address : addresses) {
            if (isInternal(address)) {
                throw new IllegalArgumentException(
                        "target host resolves to internal address: " + host + " -> " + address.getHostAddress());
            }
        }
    }

    private static boolean isExempt(String host, String allowPrivateHosts) {
        if (allowPrivateHosts == null || allowPrivateHosts.isBlank()) {
            return false;
        }
        Set<String> allowed = Arrays.stream(allowPrivateHosts.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase())
                .collect(Collectors.toSet());
        return allowed.contains("*") || allowed.contains(host.toLowerCase());
    }

    private static boolean isInternal(InetAddress address) {
        return address.isLoopbackAddress()
                || address.isAnyLocalAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress();
    }
}
