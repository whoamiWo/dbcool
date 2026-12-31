package com.nocobase.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nocobase.audit.AuditService;
import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;
import com.nocobase.config.SecurityConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * AuthController WebMvcTest(Week 27 抬红线).
 * 覆盖 /api/auth 4 个端点:
 *   POST /api/auth/login
 *   POST /api/auth/refresh
 *   POST /api/auth/password
 *   GET  /api/auth/me
 */
@WebMvcTest(AuthController.class)
@AutoConfigureMockMvc(addFilters = false)
class AuthControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockBean private SecurityConfig securityConfig;
    @MockBean private JwtAuthFilter jwtAuthFilter;
    @MockBean private UserRepository userRepository;
    @MockBean private UserRoleRepository userRoleRepository;
    @MockBean private RoleRepository roleRepository;
    @MockBean private PasswordEncoder passwordEncoder;
    @MockBean private JwtService jwtService;
    @MockBean private RefreshTokenService refreshTokenService;
    @MockBean private AuditService auditService;
    @MockBean private PasswordSecurityService passwordSecurityService;
    @MockBean private LoginFailureService loginFailureService;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    private void loginAs(UUID userId, String tenantId) {
        AuthenticatedUser principal = new AuthenticatedUser(userId, "alice", tenantId);
        Authentication auth = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.setContext(new SecurityContextImpl(auth));
    }

    private UserEntity user(UUID id, String username) {
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setUsername(username);
        u.setPasswordHash("$2a$10$hash");
        u.setDisplayName("Display " + username);
        u.setTenantId("tenant_default");
        u.setEnabled(true);
        u.setCreatedAt(Instant.parse("2026-09-01T10:00:00Z"));
        return u;
    }

    // ============ login ============

    @Test
    void login_validCredentials_returnsTokens() throws Exception {
        UUID uid = UUID.randomUUID();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user(uid, "alice")));
        when(passwordEncoder.matches("pw", "$2a$10$hash")).thenReturn(true);
        when(userRoleRepository.findByIdUserId(uid)).thenReturn(List.of());
        when(jwtService.issueAccessToken(eq(uid), eq("alice"), eq("tenant_default"), anyList())).thenReturn("ACCESS.jwt");
        when(refreshTokenService.issue(uid)).thenReturn("REFRESH.token");
        when(jwtService.getAccessTtl()).thenReturn(Duration.ofHours(1));

        String body = """
                {"username":"alice","password":"pw"}
                """;
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.access_token").value("ACCESS.jwt"))
                .andExpect(jsonPath("$.data.refresh_token").value("REFRESH.token"))
                .andExpect(jsonPath("$.data.token_type").value("Bearer"))
                .andExpect(jsonPath("$.data.expires_in").value(3600))
                .andExpect(jsonPath("$.data.user.username").value("alice"))
                .andExpect(jsonPath("$.data.user.id").value(uid.toString()));
    }

    @Test
    void login_userNotFound_returns401() throws Exception {
        when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

        String body = """
                {"username":"ghost","password":"pw"}
                """;
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        // 失败登录必须留痕（否则撞库在审计上完全不可见），且 payload 不得含密码
        verify(auditService).log(eq("unknown"), eq("anonymous"), eq("ghost"),
                eq("auth.login.failed"), eq("auth"), anyString(),
                eq(Map.of("username", "ghost", "reason", "user_not_found")));
    }

    @Test
    void login_externallyManagedAccount_returns401_withExplicitMessage() throws Exception {
        // A-2：外部托管账号（钉钉/OIDC/LDAP…）没有本地密码。
        // 修复前会落到 passwordEncoder.matches(pw, null)，只返回 false，
        // 用户看到笼统的"账号或密码错误"，无法判断应走 SSO。
        UUID uid = UUID.randomUUID();
        UserEntity ext = user(uid, "dt_user");
        ext.setPasswordHash(null);
        ext.setPasswordSet(false);
        when(userRepository.findByUsername("dt_user")).thenReturn(Optional.of(ext));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"dt_user","password":"pw"}
                                """))
                .andExpect(status().isUnauthorized());

        verify(passwordEncoder, never()).matches(anyString(), any());
    }

    @Test
    void login_disabledAccount_returns403() throws Exception {
        // A-5：禁用/离职账号不得再获得新会话
        UUID uid = UUID.randomUUID();
        UserEntity disabled = user(uid, "gone");
        disabled.setEnabled(false);
        when(userRepository.findByUsername("gone")).thenReturn(Optional.of(disabled));
        when(passwordEncoder.matches("pw", "$2a$10$hash")).thenReturn(true);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"gone","password":"pw"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void login_wrongPassword_returns401() throws Exception {
        UUID uid = UUID.randomUUID();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user(uid, "alice")));
        when(passwordEncoder.matches("bad", "$2a$10$hash")).thenReturn(false);

        String body = """
                {"username":"alice","password":"bad"}
                """;
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        // 独立事务服务负责计数与失败审计，二者必须在外层 401 回滚后仍提交。
        verify(loginFailureService).record(org.mockito.ArgumentMatchers.argThat(
                u -> uid.equals(u.getId()) && "alice".equals(u.getUsername())), eq("bad_password"));
        verify(userRepository, never()).save(any());
    }

    @Test
    void login_blankUsername_returns400() throws Exception {
        String body = """
                {"username":"","password":"pw"}
                """;
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void login_wrongPassword_persistsFailureThroughIndependentService() throws Exception {
        UUID uid = UUID.randomUUID();
        UserEntity u = user(uid, "alice");
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(u));
        when(passwordEncoder.matches("bad", "$2a$10$hash")).thenReturn(false);

        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"bad\"}"))
                .andExpect(status().isUnauthorized());

        verify(loginFailureService).record(u, "bad_password");
        verify(userRepository, never()).save(any());
    }

    @Test
    void login_lockedAccount_rejectsEvenCorrectPassword() throws Exception {
        UUID uid = UUID.randomUUID();
        UserEntity u = user(uid, "alice");
        u.setLockedUntil(Instant.now().plus(Duration.ofMinutes(10)));
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(u));
        when(passwordSecurityService.remainingLockSeconds(u)).thenReturn(600L);

        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"password\":\"pw\"}"))
                .andExpect(status().isTooManyRequests());
        verify(jwtService, never()).issueAccessToken(any(), anyString(), anyString(), anyList());
    }

    @Test
    void refresh_mustChangePassword_rejectsAndRevokesToken() throws Exception {
        UUID uid = UUID.randomUUID();
        UserEntity u = user(uid, "alice");
        u.setMustChangePassword(true);
        when(refreshTokenService.consume("REFRESH.token")).thenReturn(uid);
        when(userRepository.findById(uid)).thenReturn(Optional.of(u));

        mockMvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"REFRESH.token\"}"))
                .andExpect(status().isForbidden());
        verify(refreshTokenService).revokeAll(uid);
        verify(jwtService, never()).issueAccessToken(any(), anyString(), anyString(), anyList());
    }

    // ============ refresh ============

    @Test
    void refresh_validToken_returnsNewTokens() throws Exception {
        UUID uid = UUID.randomUUID();
        when(refreshTokenService.consume("REFRESH.token")).thenReturn(uid);
        when(userRepository.findById(uid)).thenReturn(Optional.of(user(uid, "alice")));
        when(userRoleRepository.findByIdUserId(uid)).thenReturn(List.of());
        when(jwtService.issueAccessToken(eq(uid), eq("alice"), eq("tenant_default"), anyList())).thenReturn("NEW.jwt");
        when(refreshTokenService.issue(uid)).thenReturn("NEW.REFRESH");
        when(jwtService.getAccessTtl()).thenReturn(Duration.ofHours(1));

        String body = """
                {"refreshToken":"REFRESH.token"}
                """;
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.access_token").value("NEW.jwt"))
                .andExpect(jsonPath("$.data.refresh_token").value("NEW.REFRESH"))
                .andExpect(jsonPath("$.data.token_type").value("Bearer"));
    }

    @Test
    void refresh_invalidToken_returns401() throws Exception {
        when(refreshTokenService.consume("BAD")).thenReturn(null);

        String body = """
                {"refreshToken":"BAD"}
                """;
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refresh_userNotFound_returns401() throws Exception {
        UUID uid = UUID.randomUUID();
        when(refreshTokenService.consume("OK")).thenReturn(uid);
        when(userRepository.findById(uid)).thenReturn(Optional.empty());

        String body = """
                {"refreshToken":"OK"}
                """;
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    // ============ change password ============

    @Test
    void changePassword_validOldPassword_updatesAndSaves() throws Exception {
        UUID uid = UUID.randomUUID();
        loginAs(uid, "tenant_default");
        UserEntity u = user(uid, "alice");
        when(userRepository.findById(uid)).thenReturn(Optional.of(u));
        when(passwordEncoder.matches("oldpw", "$2a$10$hash")).thenReturn(true);
        when(passwordEncoder.encode("NewPass123")).thenReturn("$2a$10$newhash");
        when(userRepository.save(any())).thenReturn(u);

        String body = """
                {"oldPassword":"oldpw","newPassword":"NewPass123"}
                """;
        mockMvc.perform(post("/api/auth/password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("密码修改成功"));
        verify(userRepository).save(any());
        verify(passwordEncoder).encode("NewPass123");
    }

    @Test
    void changePassword_wrongOldPassword_returns401() throws Exception {
        UUID uid = UUID.randomUUID();
        loginAs(uid, "tenant_default");
        when(userRepository.findById(uid)).thenReturn(Optional.of(user(uid, "alice")));
        when(passwordEncoder.matches("bad", "$2a$10$hash")).thenReturn(false);

        String body = """
                {"oldPassword":"bad","newPassword":"NewPass123"}
                """;
        mockMvc.perform(post("/api/auth/password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
        verify(userRepository, never()).save(any());
    }

    @Test
    void changePassword_userNotFound_returns404() throws Exception {
        UUID uid = UUID.randomUUID();
        loginAs(uid, "tenant_default");
        when(userRepository.findById(uid)).thenReturn(Optional.empty());

        String body = """
                {"oldPassword":"oldpw","newPassword":"NewPass123"}
                """;
        mockMvc.perform(post("/api/auth/password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isNotFound());
    }

    // ============ me ============

    @Test
    void me_returnsUserInfoAndRoles() throws Exception {
        UUID uid = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        loginAs(uid, "tenant_default");
        UserEntity u = user(uid, "alice");
        when(userRepository.findById(uid)).thenReturn(Optional.of(u));
        UserRoleEntity ur = new UserRoleEntity(uid, roleId);
        when(userRoleRepository.findByIdUserId(uid)).thenReturn(List.of(ur));
        RoleEntity role = new RoleEntity();
        role.setId(roleId);
        role.setName("admin");
        when(roleRepository.findById(roleId)).thenReturn(Optional.of(role));

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice"))
                .andExpect(jsonPath("$.data.tenant_id").value("tenant_default"))
                .andExpect(jsonPath("$.data.roles[0]").value("admin"));
    }

    @Test
    void me_userNotFound_returns404() throws Exception {
        UUID uid = UUID.randomUUID();
        loginAs(uid, "tenant_default");
        when(userRepository.findById(uid)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isNotFound());
    }
}
