package com.nocobase.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import com.nocobase.tenant.TenantContext;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** JWT 鉴权过滤器：解析成功写入上下文与租户，失败不得污染上下文。 */
class JwtAuthFilterTest {

    private JwtService jwtService;
    private JwtAuthFilter filter;
    private UserRepository userRepository;
    private PasswordSecurityService passwordSecurityService;
    private boolean chainCalled;
    private String tenantDuringChain;

    @BeforeEach
    void setUp() {
        jwtService = mock(JwtService.class);
        UserStatusService statusService = mock(UserStatusService.class);
        // A-5：默认所有账号活跃；失效场景在专门用例里单独打桩
        when(statusService.isActive(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        filter = new JwtAuthFilter(jwtService, statusService);
        userRepository = mock(UserRepository.class);
        passwordSecurityService = new PasswordSecurityService(null, userRepository);
        org.springframework.test.util.ReflectionTestUtils.setField(
                filter, "passwordSecurityService", passwordSecurityService);
        when(userRepository.findByIdAndTenantId(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> {
                    String tenant = inv.getArgument(1);
                    UserEntity u = new UserEntity();
                    u.setId(inv.getArgument(0));
                    u.setTenantId(tenant);
                    return java.util.Optional.of(u);
                });
        chainCalled = false;
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private void runFilter(MockHttpServletRequest request) throws Exception {
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            chainCalled = true;
            tenantDuringChain = TenantContext.currentTenantId();
        });
    }

    private Claims claims(String username, String tenantId, Object roles) {
        Claims c = mock(Claims.class);
        when(c.getSubject()).thenReturn(UUID.randomUUID().toString());
        when(c.get("username")).thenReturn(username);
        when(c.get("tid")).thenReturn(tenantId);
        when(c.get("roles")).thenReturn(roles);
        when(c.getIssuedAt()).thenReturn(java.util.Date.from(java.time.Instant.now()));
        return c;
    }

    @Test
    @DisplayName("有效 Bearer token → 写入认证、角色与租户上下文")
    void validToken_setsContextAndTenant() throws Exception {
        Claims goodClaims = claims("alice", "t1", List.of("admin", " "));
        when(jwtService.parseAccessToken("good")).thenReturn(goodClaims);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer good");
        runFilter(request);

        assertThat(chainCalled).isTrue();
        JwtAuthFilter.AuthenticatedUser user =
                (JwtAuthFilter.AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        assertThat(user.username()).isEqualTo("alice");
        assertThat(user.tenantId()).isEqualTo("t1");
        List<String> authorities = SecurityContextHolder.getContext().getAuthentication()
                .getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        assertThat(authorities).contains("ROLE_USER", "ROLE_ADMIN");
        // 链内租户已绑定
        assertThat(tenantDuringChain).isEqualTo("t1");
        // 过滤结束后租户上下文必须清理，避免线程池复用把 t1 带给下一个请求
        assertThat(TenantContext.currentTenantId()).isNotEqualTo("t1");
    }

    @Test
    @DisplayName("token 解析失败（claims 为 null）→ 不设置认证，请求继续")
    void invalidToken_continuesWithoutAuth() throws Exception {
        when(jwtService.parseAccessToken("bad")).thenReturn(null);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer bad");
        runFilter(request);

        assertThat(chainCalled).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("无 Authorization 头 → 直接放行")
    void noHeader_passesThrough() throws Exception {
        runFilter(new MockHttpServletRequest());

        assertThat(chainCalled).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("roles 不是 List → 仍完成认证（只带 ROLE_USER）")
    void nonListRoles_stillAuthenticates() throws Exception {
        Claims stringRolesClaims = claims("bob", "t2", "admin");
        when(jwtService.parseAccessToken("t")).thenReturn(stringRolesClaims);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer t");
        runFilter(request);

        List<String> authorities = SecurityContextHolder.getContext().getAuthentication()
                .getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        assertThat(authorities).containsExactly("ROLE_USER");
    }

    @Test
    @DisplayName("A-5：账号不活跃（禁用/离职）→ 签名有效也不得设置认证")
    void inactiveUser_tokenRejectedDespiteValidSignature() throws Exception {
        UserStatusService statusService = mock(UserStatusService.class);
        when(statusService.isActive(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        filter = new JwtAuthFilter(jwtService, statusService);

        Claims goodClaims = claims("eve", "t1", List.of());
        when(jwtService.parseAccessToken("valid-but-disabled")).thenReturn(goodClaims);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer valid-but-disabled");
        runFilter(request);

        // 链必须继续（否则 404 混淆视听），但认证上下文必须为空 → 后续 @PreAuthorize 拒绝
        assertThat(chainCalled).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void tokenIssuedBeforePasswordChange_isRejected() throws Exception {
        Claims stale = claims("alice", "t1", List.of());
        UUID userId = UUID.fromString(stale.getSubject());
        java.time.Instant issuedAt = java.time.Instant.now().minusSeconds(120);
        when(stale.getIssuedAt()).thenReturn(java.util.Date.from(issuedAt));
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setPasswordChangedAt(java.time.Instant.now().minusSeconds(30));
        user.setTenantId("t1");
        when(userRepository.findByIdAndTenantId(userId, "t1")).thenReturn(java.util.Optional.of(user));
        when(jwtService.parseAccessToken("stale")).thenReturn(stale);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer stale");

        runFilter(request);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void passwordStateDatabaseFailure_failsClosed() throws Exception {
        Claims token = claims("alice", "t1", List.of());
        when(userRepository.findByIdAndTenantId(UUID.fromString(token.getSubject()), "t1"))
                .thenThrow(new RuntimeException("database unavailable"));
        when(jwtService.parseAccessToken("db-error")).thenReturn(token);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer db-error");

        runFilter(request);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void crossTenantToken_claimsAnotherTenant_isRejectedByDatabaseLookup() throws Exception {
        // 攻击者持有 t2 租户的真实用户 ID，但把 JWT 的 tid 篡改为 t1；必须按 tid 查不到该用户而拒绝。
        Claims forged = claims("alice", "t2", List.of("admin"));
        UUID userId = UUID.fromString(forged.getSubject());
        UserEntity realUser = new UserEntity();
        realUser.setId(userId);
        realUser.setTenantId("t1");
        org.mockito.Mockito.doReturn(java.util.Optional.of(realUser))
                .when(userRepository).findByIdAndTenantId(userId, "t1");
        // 若用 findById 忽略租户查询（旧实现），会查到 realUser 并放行；重写为严格按租户过滤。
        org.mockito.Mockito.doReturn(java.util.Optional.empty())
                .when(userRepository).findByIdAndTenantId(userId, "t2");
        when(jwtService.parseAccessToken("forged-tid")).thenReturn(forged);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer forged-tid");
        runFilter(request);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
