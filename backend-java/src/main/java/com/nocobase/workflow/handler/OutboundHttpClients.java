package com.nocobase.workflow.handler;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * 构造统一的安全出站 HTTP 客户端。
 *
 * <p>与仅调用 {@link OutboundUrlGuard#ensureAllowed(String, String)} 相比，这里在
 * DNS 解析阶段再次校验目标地址，避免“校验后 DNS 被改写”的 rebinding 窗口；
 * 同时关闭自动重定向与自动重试，防止 302 跳到内网或写请求被重复投递。
 */
public final class OutboundHttpClients {

    private static final Timeout CONNECT_TIMEOUT = Timeout.ofSeconds(5);
    private static final Timeout RESPONSE_TIMEOUT = Timeout.ofSeconds(10);

    private OutboundHttpClients() {
    }

    /**
     * 创建安全 RestTemplate。
     *
     * @param allowPrivateHosts 与 {@code app.outbound.allow-private-hosts} 一致的私网豁免名单
     */
    public static RestTemplate restTemplate(String allowPrivateHosts) {
        CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(new GuardedDnsResolver(allowPrivateHosts))
                        .setMaxConnTotal(50)
                        .setMaxConnPerRoute(20)
                        .build())
                // 发送前按完整 URL 校验，覆盖 IP 字面量（不会走 DNS resolver）与端口/协议。
                .addRequestInterceptorFirst((request, entity, context) -> {
                    try {
                        OutboundUrlGuard.ensureAllowed(
                                request.getUri().toString(), allowPrivateHosts);
                    } catch (java.net.URISyntaxException e) {
                        throw new IllegalArgumentException(
                                "malformed outbound url: " + request.getRequestUri(), e);
                    }
                })
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectTimeout(CONNECT_TIMEOUT)
                        .setConnectionRequestTimeout(CONNECT_TIMEOUT)
                        .setResponseTimeout(RESPONSE_TIMEOUT)
                        .setRedirectsEnabled(false)
                        .build())
                .build();
        HttpComponentsClientHttpRequestFactory factory =
                new HttpComponentsClientHttpRequestFactory(client);
        Duration connectTimeout = Duration.ofSeconds(5);
        factory.setConnectTimeout(connectTimeout);
        factory.setConnectionRequestTimeout(connectTimeout);
        factory.setReadTimeout(Duration.ofSeconds(10));
        return new RestTemplate(factory);
    }

    /** 连接前校验 DNS 结果，任一地址命中内网即拒绝整次解析。 */
    private static final class GuardedDnsResolver implements DnsResolver {
        private final String allowPrivateHosts;

        private GuardedDnsResolver(String allowPrivateHosts) {
            this.allowPrivateHosts = allowPrivateHosts;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            return OutboundUrlGuard.resolveAndValidate(host, allowPrivateHosts);
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            return resolve(host)[0].getHostName();
        }
    }
}
