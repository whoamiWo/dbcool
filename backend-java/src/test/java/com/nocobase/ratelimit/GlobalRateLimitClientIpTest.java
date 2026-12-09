package com.nocobase.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.nocobase.quota.TenantQuotaService;
import com.nocobase.tenant.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 反代后面的限流维度：此前 key 恒为 nginx 容器 IP，登录限流 5 次/300s
 * 对全体用户共享 —— 任何人 5 次失败即把所有人锁在登录外。
 */
class GlobalRateLimitClientIpTest {

    private GlobalRateLimitFilter filter;

    @BeforeEach
    void setUp() {
        GlobalRateLimitProperties properties = new GlobalRateLimitProperties();
        filter = new GlobalRateLimitFilter(new GlobalRateLimiter(null), properties,
                mock(TenantQuotaService.class), mock(TenantRepository.class));
    }

    @Test
    @DisplayName("经内网反代时按 XFF 末尾条目（真实客户端）分别限流")
    void proxiedRequests_limitPerRealClientIp() throws Exception {
        // 登录限流 5 次/300s：两个不同客户端各打 5 次都不应 429，
        // 修复前共享一个桶，第 6 次（合计）就 429。
        for (int i = 0; i < 5; i++) {
            assertThat(hit("1.2.3.4")).isEqualTo(200);
            assertThat(hit("5.6.7.8")).isEqualTo(200);
        }
        assertThat(hit("1.2.3.4")).isEqualTo(429);
    }

    @Test
    @DisplayName("XFF 前缀可伪造，只信任 nginx 追加的末尾条目")
    void spoofedXffPrefix_usesLastEntry() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("172.18.0.2");
        request.addHeader("X-Forwarded-For", "9.9.9.9, 203.0.113.7");
        assertThat(GlobalRateLimitFilter.clientIp(request)).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("直连（公网对端）不信任 X-Forwarded-For，防伪造换桶")
    void directConnection_ignoresXff() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Forwarded-For", "1.1.1.1");
        assertThat(GlobalRateLimitFilter.clientIp(request)).isEqualTo("203.0.113.9");
    }

    private int hit(String clientIp) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("172.18.0.2"); // nginx 容器地址（私网 → 视为可信反代）
        request.addHeader("X-Forwarded-For", clientIp);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, resp) -> {});
        return response.getStatus();
    }
}
