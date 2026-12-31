package com.nocobase.auth;

import com.nocobase.audit.AuditService;
import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户管理 API(US-301, 平台 Admin 用).
 */
@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Users", description = "用户管理")
@RequestMapping("/api/admin/users")
public class UserAdminController {

    private final UserAdminService userService;
    private final UserRoleRepository userRoleRepository;
    private final AuditService auditService;

    public UserAdminController(UserAdminService userService, UserRoleRepository userRoleRepository, AuditService auditService) {
        this.userService = userService;
        this.userRoleRepository = userRoleRepository;
        this.auditService = auditService;
    }

    @GetMapping
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", userService.listAll(user.tenantId()).stream().map(this::toDto).toList());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> get(@PathVariable UUID id,
                                   @AuthenticationPrincipal AuthenticatedUser user) {
        Map<String, Object> dto = toDto(userService.get(id, user.tenantId()));
        dto.put("roles", userService.getUserRoles(id).stream().map(this::toRoleDto).toList());
        return Map.of("code", 0, "message", "success", "data", dto);
    }

    @PostMapping
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @Transactional
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody @Valid CreateUserRequest req,
            @AuthenticationPrincipal AuthenticatedUser user) {
        UserEntity u = userService.create(req.username(), req.password(), req.displayName(), user.tenantId());
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.create", "user", u.getId().toString(),
                auditPayload("username", req.username(), "display_name", u.getDisplayName()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("code", 0, "message", "success", "data", toDto(u)));
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @Transactional
    public Map<String, Object> update(
            @PathVariable UUID id,
            @RequestBody UpdateUserRequest req,
            @AuthenticationPrincipal AuthenticatedUser user) {
        UserEntity before = userService.get(id, user.tenantId());
        UserEntity u = userService.updateProfile(id, user.tenantId(),
                new UserAdminService.UserProfilePatch(
                        req.displayName(), req.email(), req.phone(), req.position(),
                        req.employeeNo(), req.avatarUrl(), req.managerId(),
                        req.departmentId(), req.status(), req.enabled()));
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.update", "user", id.toString(),
                Map.of("before", toDto(before), "after", toDto(u)));
        return Map.of("code", 0, "message", "success", "data", toDto(u));
    }

    @PostMapping("/{id}/password")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> resetPassword(
            @PathVariable UUID id,
            @RequestBody Map<String, String> body,
            @AuthenticationPrincipal AuthenticatedUser user) {
        userService.resetPassword(id, body.get("password"), user.tenantId());
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.password.reset", "user", id.toString(),
                Map.of());
        return Map.of("code", 0, "message", "password reset");
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @Transactional
    public Map<String, Object> delete(
            @PathVariable UUID id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        UserEntity before = userService.get(id, user.tenantId());
        // 必须先于 users 删除入队：同一事务提交时 Hibernate 按入队顺序执行 DELETE，
        // 若先删 users 会触发 DB 外键 ON DELETE CASCADE 先删 user_roles，
        // 随后 JPA 再删 user_roles 会因影响行数为 0 抛 StaleObjectStateException(500)。
        userRoleRepository.deleteByIdUserId(id);
        userService.delete(id, user.tenantId());
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.delete", "user", id.toString(),
                auditPayload("username", before.getUsername(), "display_name", before.getDisplayName()));
        return Map.of("code", 0, "message", "deleted");
    }

    @PostMapping("/{id}/roles/{roleId}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @Transactional
    public Map<String, Object> assignRole(
            @PathVariable UUID id,
            @PathVariable UUID roleId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        userService.assignRole(id, roleId, user.tenantId());
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.role.assign", "user", id.toString(),
                Map.of("role_id", roleId.toString()));
        return Map.of("code", 0, "message", "assigned");
    }

    @DeleteMapping("/{id}/roles/{roleId}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @Transactional
    public Map<String, Object> removeRole(
            @PathVariable UUID id,
            @PathVariable UUID roleId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        userService.removeRole(id, roleId, user.tenantId());
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.role.revoke", "user", id.toString(),
                Map.of("role_id", roleId.toString()));
        return Map.of("code", 0, "message", "removed");
    }

    @GetMapping("/{id}/effective-permissions")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> effectivePermissions(@PathVariable UUID id,
                                                    @AuthenticationPrincipal AuthenticatedUser user) {
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "user.permissions.view", "user", id.toString(),
                Map.of());
        return Map.of("code", 0, "message", "success",
                "data", userService.getEffectivePermissions(id, user.tenantId()));
    }

    private static Map<String, Object> auditPayload(Object... kv) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private Map<String, Object> toDto(UserEntity u) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", u.getId().toString());
        dto.put("username", u.getUsername());
        dto.put("display_name", u.getDisplayName() != null ? u.getDisplayName() : u.getUsername());
        dto.put("tenant_id", u.getTenantId());
        dto.put("enabled", u.isEnabled());
        dto.put("created_at", u.getCreatedAt() != null ? u.getCreatedAt().toString() : null);
        // E1 组织/档案字段（管理端可见，含手机号 —— 本端点已限定 ADMIN）
        dto.put("email", u.getEmail());
        dto.put("phone", u.getPhone());
        dto.put("position", u.getPosition());
        dto.put("employee_no", u.getEmployeeNo());
        dto.put("avatar_url", u.getAvatarUrl());
        dto.put("status", u.getStatus());
        dto.put("password_set", u.isPasswordSet());
        dto.put("department_id", u.getDepartmentId() == null ? null : u.getDepartmentId().toString());
        dto.put("manager_id", u.getManagerId() == null ? null : u.getManagerId().toString());
        dto.put("joined_at", u.getJoinedAt() == null ? null : u.getJoinedAt().toString());
        return dto;
    }

    private String resolveManagerName(UserEntity u) {
        if (u.getManagerId() == null) return null;
        try {
            UserEntity m = userService.get(u.getManagerId(), u.getTenantId());
            return m != null ? (m.getDisplayName() != null ? m.getDisplayName() : m.getUsername()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> toRoleDto(RoleEntity r) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", r.getId().toString());
        dto.put("name", r.getName());
        dto.put("description", r.getDescription() != null ? r.getDescription() : "");
        return dto;
    }

    public record CreateUserRequest(
            @NotBlank String username,
            @NotBlank String password,
            String displayName
    ) {}

    public record UpdateUserRequest(
            String displayName,
            Boolean enabled,
            String email,
            String phone,
            String position,
            String employeeNo,
            String avatarUrl,
            UUID managerId,
            UUID departmentId,
            String status
    ) {}
}
