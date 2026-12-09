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
 * <p>工作流 HTTP 节点、Webhook、通知渠道等目标 URL 可由租户内用户配置，若不校验，
 * 后端就成了打内网的跳板。企业内网集成需要访问私网时，由运维在
 * {@code app.outbound.allow-private-hosts} 显式列出主机名（逗号分隔，{@code *} 表示全部放行）。
 *
 * <p>本类同时负责“解析时校验”：{@link #resolveAndValidate(String, String)} 会拒绝任一
 * 指向内网的结果，供自定义 DNS resolver 在建立连接前调用，避免校验与请求之间发生
 * DNS rebinding。重定向由调用方使用 {@link OutboundHttpClients} 创建的客户端关闭。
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
        String host = normalizeHost(uri.getHost());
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
            // 解析失败时不放行：出站校验必须 fail-closed，不能把判断权交给后续请求。
            throw new IllegalArgumentException("target host unresolvable: " + host, e);
        }
        ensurePublicAddresses(host, addresses);
    }

    /**
     * 在建立连接前解析并校验主机。DNS resolver 每次连接都会调用本方法，
     * 因此即使首次校验后 DNS 记录被改写，真正的连接地址仍会被拦截。
     *
     * @throws UnknownHostException 解析失败或任一解析结果属于内网时抛出
     */
    public static InetAddress[] resolveAndValidate(String host, String allowPrivateHosts)
            throws UnknownHostException {
        String normalized = normalizeHost(host);
        if (normalized == null || normalized.isBlank()) {
            throw new UnknownHostException("host is blank");
        }
        InetAddress[] addresses = InetAddress.getAllByName(normalized);
        if (isExempt(normalized, allowPrivateHosts)) {
            return addresses;
        }
        if (addresses.length == 0) {
            throw new UnknownHostException("host resolves to no address: " + normalized);
        }
        for (InetAddress address : addresses) {
            if (isInternal(address)) {
                log.warn("[outbound-guard] DNS 解析命中内网地址，拒绝连接: {} -> {}",
                        normalized, address.getHostAddress());
                throw new UnknownHostException(
                        "target host resolves to internal address: " + normalized
                                + " -> " + address.getHostAddress());
            }
        }
        return addresses;
    }

    static boolean isExempt(String host, String allowPrivateHosts) {
        if (allowPrivateHosts == null || allowPrivateHosts.isBlank()) {
            return false;
        }
        Set<String> allowed = Arrays.stream(allowPrivateHosts.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> normalizeHost(s).toLowerCase())
                .collect(Collectors.toSet());
        String normalized = normalizeHost(host);
        return normalized != null
                && (allowed.contains("*") || allowed.contains(normalized.toLowerCase()));
    }

    private static void ensurePublicAddresses(String host, InetAddress[] addresses) {
        if (addresses.length == 0) {
            throw new IllegalArgumentException("target host resolves to no address: " + host);
        }
        for (InetAddress address : addresses) {
            if (isInternal(address)) {
                throw new IllegalArgumentException(
                        "target host resolves to internal address: " + host
                                + " -> " + address.getHostAddress());
            }
        }
    }

    static boolean isInternal(InetAddress address) {
        if (address.isLoopbackAddress()
                || address.isAnyLocalAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (b.length == 4) {
            return isInternalIpv4(b, 0);
        }
        if (b.length == 16) {
            return isInternalIpv6(b);
        }
        return true;
    }

    /** 覆盖 0/8、10/8、100.64/10、127/8、169.254/16、172.16/12、192.168/16、保留/文档/组播段。 */
    private static boolean isInternalIpv4(byte[] b, int offset) {
        int a = b[offset] & 0xff;
        int c = b[offset + 1] & 0xff;
        int d = b[offset + 2] & 0xff;
        return a == 0
                || a == 10
                || (a == 100 && c >= 64 && c <= 127)
                || a == 127
                || (a == 169 && c == 254)
                || (a == 172 && c >= 16 && c <= 31)
                || (a == 192 && c == 168)
                || (a == 192 && c == 0 && (d == 0 || d == 2))
                || (a == 192 && c == 88 && d == 99)
                || (a == 198 && (c == 18 || c == 19))
                || (a == 198 && c == 51 && d == 100)
                || (a == 203 && c == 0 && d == 113)
                || a >= 224;
    }

    private static boolean isInternalIpv6(byte[] b) {
        // fc00::/7（Unique Local Address）
        if ((b[0] & 0xfe) == 0xfc) {
            return true;
        }
        // NAT64 64:ff9b::/96 与 64:ff9b:1::/48，可内嵌私网 IPv4
        if (b[0] == 0 && (b[1] & 0xff) == 0x64
                && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b
                && (isZero(b, 4, 12)
                        || ((b[4] & 0xff) == 0x00 && (b[5] & 0xff) == 0x01))) {
            return true;
        }
        // IPv4-mapped ::ffff:0:0/96 与 IPv4-compatible ::/96 按内嵌 IPv4 判断
        if (isZero(b, 0, 10) && ((b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff
                || (b[10] == 0 && b[11] == 0))) {
            return isInternalIpv4(new byte[] {b[12], b[13], b[14], b[15]}, 0);
        }
        // 2001:db8::/32 文档段、100::/64 丢弃段、2001::/32 Teredo、2002::/16 6to4
        if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01
                && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) {
            return true;
        }
        if ((b[0] & 0xff) == 0x01 && (b[1] & 0xff) == 0x00 && isZero(b, 2, 14)) {
            return true;
        }
        if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && isZero(b, 2, 4)) {
            return true;
        }
        return (b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x02;
    }

    private static boolean isZero(byte[] bytes, int from, int toExclusive) {
        for (int i = from; i < toExclusive; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return null;
        }
        String trimmed = host.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }
}
