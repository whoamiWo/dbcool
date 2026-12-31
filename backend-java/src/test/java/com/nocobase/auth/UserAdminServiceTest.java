package com.nocobase.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

/**
 * UserAdminService 单测(Week 32).
 * 覆盖 9 个方法:list/get/create/update/resetPassword/delete/getUserRoles/assignRole/removeRole/getEffectivePermissions.
 */
class UserAdminServiceTest {

    private UserRepository userRepository;
    private UserRoleRepository userRoleRepository;
    private RoleRepository roleRepository;
    private PasswordEncoder passwordEncoder;
    private UserAdminService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        userRoleRepository = mock(UserRoleRepository.class);
        roleRepository = mock(RoleRepository.class);
        passwordEncoder = mock(PasswordEncoder.class);
        service = new UserAdminService(userRepository, userRoleRepository,
                roleRepository, passwordEncoder, mock(UserStatusService.class));
        when(userRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(passwordEncoder.encode(any())).thenReturn("hashed-password");
    }

    private UserEntity makeUser() {
        UserEntity u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setUsername("alice");
        u.setPasswordHash("hashed");
        u.setTenantId("tenant_default");
        u.setDisplayName("Alice");
        u.setEnabled(true);
        u.setCreatedAt(Instant.now());
        return u;
    }

    private RoleEntity makeRole(String name) {
        RoleEntity r = new RoleEntity();
        r.setId(UUID.randomUUID());
        r.setName(name);
        r.setDescription(name + " role");
        r.setTenantId("tenant_default");
        return r;
    }

    private UserRoleEntity makeUserRole(UUID userId, UUID roleId) {
        UserRoleEntity ur = new UserRoleEntity(userId, roleId);
        return ur;
    }

    // ============ listAll / get ============

    @Test
    void listAll_returnsAll() {
        when(userRepository.findByTenantIdOrderByCreatedAtDesc("tenant_default")).thenReturn(List.of(makeUser(), makeUser()));
        assertEquals(2, service.listAll("tenant_default").size());
    }

    @Test
    void get_found_returnsUser() {
        UserEntity u = makeUser();
        when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        assertEquals(u, service.get(u.getId()));
    }

    @Test
    void get_notFound_throws404() {
        UUID id = UUID.randomUUID();
        when(userRepository.findById(id)).thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.get(id));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    // ============ create ============

    @Test
    void create_newUser_succeeds() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.empty());
        UserEntity u = service.create("alice", "Pass12345", "Alice Display", "tenant_default");
        assertEquals("alice", u.getUsername());
        assertEquals("Alice Display", u.getDisplayName());
        assertTrue(u.isEnabled());
        assertEquals("tenant_default", u.getTenantId());
        verify(passwordEncoder).encode("Pass12345");
    }

    @Test
    void create_nullDisplayName_fallsBackToUsername() {
        when(userRepository.findByUsername("bob")).thenReturn(Optional.empty());
        UserEntity u = service.create("bob", "Pass12345", null, "tenant_default");
        assertEquals("bob", u.getDisplayName());
    }

    @Test
    void create_duplicateUsername_throws409() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(makeUser()));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create("alice", "p", "d", "tenant_default"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    // ============ update with tenantId ============

    @Test
    void update_withTenantId_applies() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));
        UserEntity updated = service.update(u.getId(), "New Name", null, "tenant_default");
        assertEquals("New Name", updated.getDisplayName());
        assertTrue(updated.isEnabled());
    }

    @Test
    void update_wrongTenant_throws404() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_wrong")).thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.update(u.getId(), "New Name", null, "tenant_wrong"));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void update_disabling_setsManualDisableReason() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));

        UserEntity updated = service.update(u.getId(), null, false, "tenant_default");

        assertFalse(updated.isEnabled());
        assertEquals(UserEntity.DISABLE_REASON_MANUAL, updated.getDisableReason());
        assertTrue(updated.isManuallyDisabled());
    }

    @Test
    void update_enabling_clearsDisableReason() {
        UserEntity u = makeUser();
        u.setEnabled(false);
        u.setDisableReason(UserEntity.DISABLE_REASON_MANUAL);
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));

        UserEntity updated = service.update(u.getId(), null, true, "tenant_default");

        assertTrue(updated.isEnabled());
        assertEquals(null, updated.getDisableReason());
    }

    @Test
    void updateProfile_disabledStatus_forcesManualReason() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));

        UserEntity updated = service.updateProfile(u.getId(), "tenant_default",
                new UserAdminService.UserProfilePatch(null, null, null, null,
                        null, null, null, null, UserStatus.DISABLED, null));

        assertFalse(updated.isEnabled());
        assertEquals(UserEntity.DISABLE_REASON_MANUAL, updated.getDisableReason());
    }

    @Test
    void updateProfile_profileOnlyEdit_preservesResignedReason() {
        // G5：纯资料编辑不得把同步写入的 RESIGNED 改成 MANUAL，
        // 否则该用户重新出现在外部组织时无法自动恢复。
        UserEntity u = makeUser();
        u.setStatus(UserStatus.RESIGNED);
        u.setEnabled(false);
        u.setDisableReason(UserEntity.DISABLE_REASON_RESIGNED);
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));

        UserEntity updated = service.updateProfile(u.getId(), "tenant_default",
                new UserAdminService.UserProfilePatch("新名字", null, null, null,
                        null, null, null, null, null, null));

        assertEquals("新名字", updated.getDisplayName());
        assertFalse(updated.isEnabled());
        assertEquals(UserEntity.DISABLE_REASON_RESIGNED, updated.getDisableReason());
        assertFalse(updated.isManuallyDisabled());
    }

    @Test
    void updateProfile_profileOnlyEdit_preservesManualReason() {
        UserEntity u = makeUser();
        u.setStatus(UserStatus.DISABLED);
        u.setEnabled(false);
        u.setDisableReason(UserEntity.DISABLE_REASON_MANUAL);
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));

        UserEntity updated = service.updateProfile(u.getId(), "tenant_default",
                new UserAdminService.UserProfilePatch(null, "new@example.com", null, null,
                        null, null, null, null, null, null));

        assertEquals("new@example.com", updated.getEmail());
        assertFalse(updated.isEnabled());
        assertEquals(UserEntity.DISABLE_REASON_MANUAL, updated.getDisableReason());
    }

    @Test
    void updateProfile_explicitDisable_stillSetsManualReason() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));

        UserEntity updated = service.updateProfile(u.getId(), "tenant_default",
                new UserAdminService.UserProfilePatch(null, null, null, null,
                        null, null, null, null, null, false));

        assertFalse(updated.isEnabled());
        assertEquals(UserEntity.DISABLE_REASON_MANUAL, updated.getDisableReason());
    }

    // ============ resetPassword with tenantId ============

    @Test
    void resetPassword_withTenantId_encodesNewPassword() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));
        service.resetPassword(u.getId(), "NewPass123", "tenant_default");
        verify(passwordEncoder).encode("NewPass123");
        assertEquals("hashed-password", u.getPasswordHash());
        verify(userRepository).save(u);
    }

    @Test
    void resetPassword_wrongTenant_throws404() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_wrong")).thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resetPassword(u.getId(), "NewPass123", "tenant_wrong"));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    // ============ delete ============

    @Test
    void delete_withTenantId_checksOwnership_thenDeletes() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_default")).thenReturn(Optional.of(u));
        doNothing().when(userRepository).delete(u);
        service.delete(u.getId(), "tenant_default");
        verify(userRepository).delete(u);
    }

    @Test
    void delete_wrongTenant_throws404() {
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(u.getId(), "tenant_wrong")).thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.delete(u.getId(), "tenant_wrong"));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void delete_delegatesToTenantScopedGet() {
        UUID id = UUID.randomUUID();
        UserEntity u = makeUser();
        when(userRepository.findByIdAndTenantId(id, "tenant_default")).thenReturn(Optional.of(u));
        doNothing().when(userRepository).delete(u);

        service.delete(id, "tenant_default");
        verify(userRepository).delete(u);
    }

    // ============ getUserRoles ============

    @Test
    void getUserRoles_returnsMappedRoles() {
        UUID userId = UUID.randomUUID();
        RoleEntity role = makeRole("admin");
        UserRoleEntity ur = makeUserRole(userId, role.getId());
        when(userRoleRepository.findByIdUserId(userId)).thenReturn(List.of(ur));
        when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));

        List<RoleEntity> roles = service.getUserRoles(userId);
        assertEquals(1, roles.size());
        assertEquals("admin", roles.get(0).getName());
    }

    @Test
    void getUserRoles_orphanRole_skipped() {
        UUID userId = UUID.randomUUID();
        UUID orphanRoleId = UUID.randomUUID();
        UserRoleEntity ur = makeUserRole(userId, orphanRoleId);
        when(userRoleRepository.findByIdUserId(userId)).thenReturn(List.of(ur));
        when(roleRepository.findById(orphanRoleId)).thenReturn(Optional.empty());

        List<RoleEntity> roles = service.getUserRoles(userId);
        assertEquals(0, roles.size());
    }

    // ============ assignRole ============

    @Test
    void assignRole_newAssignment_saves() {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        when(userRepository.findByIdAndTenantId(userId, "tenant_default")).thenReturn(Optional.of(makeUser()));
        when(userRoleRepository.findById(any())).thenReturn(Optional.empty());
        when(roleRepository.findByIdAndTenantId(roleId, "tenant_default")).thenReturn(Optional.of(makeRole("test-role")));

        service.assignRole(userId, roleId, "tenant_default");

        ArgumentCaptor<UserRoleEntity> cap = ArgumentCaptor.forClass(UserRoleEntity.class);
        verify(userRoleRepository).save(cap.capture());
        assertEquals(userId, cap.getValue().getId().getUserId());
        assertEquals(roleId, cap.getValue().getId().getRoleId());
    }

    @Test
    void assignRole_alreadyAssigned_noOp() {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UserRoleEntity existing = makeUserRole(userId, roleId);
        when(userRepository.findByIdAndTenantId(userId, "tenant_default")).thenReturn(Optional.of(makeUser()));
        when(roleRepository.findByIdAndTenantId(roleId, "tenant_default")).thenReturn(Optional.of(makeRole("test-role")));
        when(userRoleRepository.findById(any())).thenReturn(Optional.of(existing));

        service.assignRole(userId, roleId, "tenant_default");

        verify(userRoleRepository, times(0)).save(any());
    }

    @Test
    void assignRole_roleNotFound_throwsBadRequest() {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        when(userRepository.findByIdAndTenantId(userId, "tenant_default")).thenReturn(Optional.of(makeUser()));
        when(userRoleRepository.findById(any())).thenReturn(Optional.empty());
        when(roleRepository.findByIdAndTenantId(roleId, "tenant_default")).thenReturn(Optional.empty());

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.assignRole(userId, roleId, "tenant_default"));
    }

    // ============ removeRole ============

    @Test
    void removeRole_callsDeleteById() {
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();

        when(userRepository.findByIdAndTenantId(userId, "tenant_default")).thenReturn(Optional.of(makeUser()));
        when(roleRepository.findByIdAndTenantId(roleId, "tenant_default")).thenReturn(Optional.of(makeRole("test-role")));

        service.removeRole(userId, roleId, "tenant_default");

        ArgumentCaptor<UserRoleEntity.UserRoleId> cap =
                ArgumentCaptor.forClass(UserRoleEntity.UserRoleId.class);
        verify(userRoleRepository).deleteById(cap.capture());
        assertEquals(userId, cap.getValue().getUserId());
        assertEquals(roleId, cap.getValue().getRoleId());
    }

    // ============ getEffectivePermissions ============

    @Test
    void getEffectivePermissions_returnsRolesAndPolicies() {
        UUID userId = UUID.randomUUID();
        RoleEntity admin = makeRole("admin");
        RoleEntity editor = makeRole("editor");
        UserRoleEntity ur1 = makeUserRole(userId, admin.getId());
        UserRoleEntity ur2 = makeUserRole(userId, editor.getId());
        when(userRoleRepository.findByIdUserId(userId))
                .thenReturn(List.of(ur1, ur2));
        when(roleRepository.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(roleRepository.findById(editor.getId())).thenReturn(Optional.of(editor));

        Map<String, Object> perms = service.getEffectivePermissions(userId, "tenant");

        assertEquals(userId.toString(), perms.get("user_id"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> roleDtos = (List<Map<String, Object>>) perms.get("roles");
        assertEquals(2, roleDtos.size());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> policies = (List<Map<String, Object>>) perms.get("policies_summary");
        assertEquals(2, policies.size());
        // policies_summary 每个 role 一条
        assertNotNull(policies.get(0).get("role_id"));
        assertNotNull(policies.get(0).get("role_name"));
    }
}
