package com.nocobase.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nocobase.audit.AuditService;
import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;
import com.nocobase.config.SecurityConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;

/**
 * UserAdminController WebMvcTest(Week 26 抬红线).
 * 覆盖 /api/admin/users 9 个端点:
 *   GET    /api/admin/users
 *   GET    /api/admin/users/{id}
 *   POST   /api/admin/users
 *   PATCH  /api/admin/users/{id}
 *   POST   /api/admin/users/{id}/password
 *   DELETE /api/admin/users/{id}
 *   POST   /api/admin/users/{id}/roles/{roleId}
 *   DELETE /api/admin/users/{id}/roles/{roleId}
 *   GET    /api/admin/users/{id}/effective-permissions
 */
@WebMvcTest(UserAdminController.class)
@AutoConfigureMockMvc(addFilters = false)
class UserAdminControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockBean private SecurityConfig securityConfig;
    @MockBean private JwtAuthFilter jwtAuthFilter;
    @MockBean private UserAdminService userService;
    @MockBean private UserRoleRepository userRoleRepository;
    @MockBean private AuditService auditService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        doNothing().when(auditService).log(any(), any(), any(), any(), any(), any(), any());
    }

    private UserEntity user(UUID id, String username) {
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setUsername(username);
        u.setDisplayName("Display " + username);
        u.setTenantId("tenant_default");
        u.setEnabled(true);
        u.setCreatedAt(Instant.parse("2026-09-01T10:00:00Z"));
        return u;
    }

    private RoleEntity role(UUID id, String name) {
        RoleEntity r = new RoleEntity();
        r.setId(id);
        r.setName(name);
        r.setDescription(name + " desc");
        return r;
    }

    @Test
    void list_returnsAllUsers() throws Exception {
        UUID u1 = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new AuthenticatedUser(u1, "admin", "tenant_admin"), null,
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        when(userService.listAll("tenant_admin")).thenReturn(List.of(user(u1, "alice"), user(UUID.randomUUID(), "bob")));

        mockMvc.perform(get("/api/admin/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(u1.toString()))
                .andExpect(jsonPath("$.data[0].username").value("alice"))
                .andExpect(jsonPath("$.data[0].display_name").value("Display alice"))
                .andExpect(jsonPath("$.data[0].enabled").value(true));
    }

    @Test
    void get_returnsUserWithRoles() throws Exception {
        UUID uid = UUID.randomUUID();
        UUID rid = UUID.randomUUID();
        when(userService.get(uid, "tenant_admin")).thenReturn(user(uid, "alice"));
        when(userService.getUserRoles(uid)).thenReturn(List.of(role(rid, "admin")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        mockMvc.perform(get("/api/admin/users/{id}", uid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice"))
                .andExpect(jsonPath("$.data.roles[0].name").value("admin"))
                .andExpect(jsonPath("$.data.roles[0].id").value(rid.toString()));
    }

    @Test
    void create_validRequest_returns201() throws Exception {
        UUID uid = UUID.randomUUID();
        when(userService.create(eq("alice"), eq("pw"), any(), eq("tenant_admin"))).thenReturn(user(uid, "alice"));

        String body = """
                {"username":"alice","password":"pw","displayName":"Alice"}
                """;
        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(post("/api/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void create_validRequest_createsInCallingTenant() throws Exception {
        UUID uid = UUID.randomUUID();
        UserEntity createdUser = user(uid, "alice");
        createdUser.setTenantId("tenant_admin");
        when(userService.create(eq("alice"), eq("pw"), any(), eq("tenant_admin"))).thenReturn(createdUser);

        String body = """
                {"username":"alice","password":"pw","displayName":"Alice"}
                """;
        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(post("/api/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.tenant_id").value("tenant_admin"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void create_blankUsername_returns400() throws Exception {
        String body = """
                {"username":"","password":"pw","displayName":"X"}
                """;
        mockMvc.perform(post("/api/admin/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void update_partialFields_returnsUpdatedUser() throws Exception {
        UUID uid = UUID.randomUUID();
        when(userService.get(uid, "tenant_admin")).thenReturn(user(uid, "alice"));
        when(userService.updateProfile(eq(uid), eq("tenant_admin"),
                any(UserAdminService.UserProfilePatch.class)))
                .thenReturn(user(uid, "alice"));

        String body = """
                {"displayName":"New Name","enabled":false}
                """;
        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(patch("/api/admin/users/{id}", uid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void update_wrongTenant_returns404() throws Exception {
        UUID uid = UUID.randomUUID();
        when(userService.updateProfile(eq(uid), eq("tenant_other"),
                any(UserAdminService.UserProfilePatch.class)))
                .thenThrow(new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "User 不存在"));

        String body = """
                {"displayName":"X"}
                """;
        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_other"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(patch("/api/admin/users/{id}", uid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isNotFound());
        SecurityContextHolder.clearContext();
    }

    @Test
    void resetPassword_returnsSuccess() throws Exception {
        UUID uid = UUID.randomUUID();
        doNothing().when(userService).resetPassword(eq(uid), eq("newpw"), eq("tenant_admin"));

        String body = """
                {"password":"newpw"}
                """;
        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(post("/api/admin/users/{id}/password", uid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("password reset"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void resetPassword_wrongTenant_returns404() throws Exception {
        UUID uid = UUID.randomUUID();
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "User 不存在"))
                .when(userService).resetPassword(eq(uid), eq("newpw"), eq("tenant_other"));

        String body = """
                {"password":"newpw"}
                """;
        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_other"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(post("/api/admin/users/{id}/password", uid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isNotFound());
        SecurityContextHolder.clearContext();
    }

    @Test
    void delete_removesUserAndRoles() throws Exception {
        UUID uid = UUID.randomUUID();
        when(userService.get(uid, "tenant_admin")).thenReturn(user(uid, "alice"));
        doNothing().when(userService).delete(eq(uid), eq("tenant_admin"));
        doNothing().when(userRoleRepository).deleteByIdUserId(uid);

        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(delete("/api/admin/users/{id}", uid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("deleted"));
        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(userRoleRepository, userService);
        inOrder.verify(userRoleRepository).deleteByIdUserId(uid);
        inOrder.verify(userService).delete(eq(uid), eq("tenant_admin"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void delete_wrongTenant_returns404_andUserExists() throws Exception {
        UUID uid = UUID.randomUUID();
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "User 不存在"))
                .when(userService).delete(eq(uid), eq("tenant_other"));

        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_other"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(delete("/api/admin/users/{id}", uid))
                .andExpect(status().isNotFound());
        SecurityContextHolder.clearContext();
    }

    @Test
    void assignRole_returnsAssigned() throws Exception {
        UUID uid = UUID.randomUUID();
        UUID rid = UUID.randomUUID();
        doNothing().when(userService).assignRole(uid, rid, "tenant_admin");

        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(post("/api/admin/users/{id}/roles/{roleId}", uid, rid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("assigned"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void removeRole_returnsRemoved() throws Exception {
        UUID uid = UUID.randomUUID();
        UUID rid = UUID.randomUUID();
        doNothing().when(userService).removeRole(uid, rid, "tenant_admin");

        var auth = new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(uid, "admin", "tenant_admin"), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        mockMvc.perform(delete("/api/admin/users/{id}/roles/{roleId}", uid, rid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("removed"));
        SecurityContextHolder.clearContext();
    }

    @Test
    void effectivePermissions_returnsData() throws Exception {
        UUID uid = UUID.randomUUID();
        AuthenticatedUser currentUser = new AuthenticatedUser(uid, "admin", "tenant_admin");
        when(userService.getEffectivePermissions(uid, "tenant_admin")).thenReturn(Map.of(
                "permissions", List.of("read", "write"),
                "source", Map.of("role", "admin")
        ));

        SecurityContextHolder.setContext(new SecurityContextImpl(
                new UsernamePasswordAuthenticationToken(currentUser, null)));
        
        try {
            mockMvc.perform(get("/api/admin/users/{id}/effective-permissions", uid))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.permissions[0]").value("read"))
                    .andExpect(jsonPath("$.data.source.role").value("admin"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
