package com.nocobase.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nocobase.audit.AuditService;
import com.nocobase.tenant.TenantContext;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;

/**
 * 角色 + ACL 策略 API(US-302 ~ US-307 + US-308 角色继承).
 */
@RestController
@Tag(name = "Roles & ACL", description = "角色 + ACL 策略 + 角色继承")
@RequestMapping("/api/admin")
public class RoleAclController {

    private final RoleRepository roleRepository;
    private final AclPolicyRepository aclRepository;
    private final AuditService auditService;

    public RoleAclController(RoleRepository roleRepository, AclPolicyRepository aclRepository, AuditService auditService) {
        this.roleRepository = roleRepository;
        this.aclRepository = aclRepository;
        this.auditService = auditService;
    }

    // ============================================================
    //  Roles
    // ============================================================

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @GetMapping("/roles")
    public Map<String, Object> listRoles() {
        return Map.of("code", 0, "message", "success",
                "data", roleRepository.findByTenantIdOrderByCreatedAt(TenantContext.currentTenantId())
                        .stream().map(this::roleDto).toList());
    }

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @PostMapping("/roles")
    @Transactional
    public ResponseEntity<Map<String, Object>> createRole(@RequestBody @Valid CreateRoleRequest req,
            @AuthenticationPrincipal AuthenticatedUser user) {
        if (roleRepository.existsByNameAndTenantId(req.name(), TenantContext.currentTenantId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "角色名已存在");
        }
        RoleEntity r = new RoleEntity();
        r.setId(UUID.randomUUID());
        r.setName(req.name());
        r.setDescription(req.description());
        r.setParentRoleId(req.parentRoleId());  // US-308
        r.setTenantId(TenantContext.currentTenantId());
        r.setCreatedAt(Instant.now());
        if (req.parentRoleId() != null) {
            assertNoCycle(r.getId(), req.parentRoleId());
        }
        RoleEntity saved = roleRepository.save(r);
        auditService.log(TenantContext.currentTenantId(), actorId(user), actorName(user),
                "role.create", "role", saved.getId().toString(),
                auditPayload("name", req.name(), "description", req.description(),
                        "parent_role_id", req.parentRoleId()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("code", 0, "message", "success", "data", roleDto(saved)));
    }

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @PutMapping("/roles/{id}")
    @Transactional
    public Map<String, Object> updateRole(@PathVariable UUID id, @RequestBody UpdateRoleRequest req,
            @AuthenticationPrincipal AuthenticatedUser user) {
        RoleEntity r = roleRepository.findByIdAndTenantId(id, TenantContext.currentTenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Role 不存在"));
        Map<String, Object> before = roleDto(r);
        if (req.name() != null) r.setName(req.name());
        if (req.description() != null) r.setDescription(req.description());
        if (req.parentRoleId() != null) {
            assertNoCycle(r.getId(), req.parentRoleId());
            r.setParentRoleId(req.parentRoleId());
        }
        RoleEntity saved = roleRepository.save(r);
        auditService.log(TenantContext.currentTenantId(), actorId(user), actorName(user),
                "role.update", "role", id.toString(),
                auditPayload("before", before, "after", roleDto(saved)));
        return Map.of("code", 0, "message", "success", "data", roleDto(saved));
    }

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @DeleteMapping("/roles/{id}")
    @Transactional
    public Map<String, Object> deleteRole(@PathVariable UUID id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        Map<String, Object> before = roleDto(roleRepository.findByIdAndTenantId(id, TenantContext.currentTenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Role 不存在")));
        // 清空子角色引用此 role 的 parent_role_id(避免 FK 失败)
        for (RoleEntity child : roleRepository.findByParentRoleId(id)) {
            child.setParentRoleId(null);
            roleRepository.save(child);
        }
        List<Map<String, Object>> deletedAcls = aclRepository.findByRoleIdAndTenantId(id, TenantContext.currentTenantId())
                .stream().map(this::aclDto).toList();
        aclRepository.findByRoleIdAndTenantId(id, TenantContext.currentTenantId())
                .forEach(p -> aclRepository.deleteById(p.getId()));
        roleRepository.deleteById(id);
        auditService.log(TenantContext.currentTenantId(), actorId(user), actorName(user),
                "role.delete", "role", id.toString(),
                auditPayload("before", before, "deleted_acls", deletedAcls));
        return Map.of("code", 0, "message", "deleted");
    }

    /**
     * US-308: 返回所有 role 的树形结构(按 parent_role_id 嵌套).
     */
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @GetMapping("/roles/tree")
    public Map<String, Object> roleTree() {
        List<RoleEntity> all = roleRepository.findByTenantIdOrderByCreatedAt(TenantContext.currentTenantId());
        Map<UUID, List<RoleEntity>> byParent = all.stream()
                .filter(r -> r.getParentRoleId() != null)
                .collect(Collectors.groupingBy(RoleEntity::getParentRoleId));
        List<Map<String, Object>> roots = all.stream()
                .filter(r -> r.getParentRoleId() == null)
                .map(r -> toTreeNode(r, byParent))
                .toList();
        return Map.of("code", 0, "message", "success", "data", roots);
    }

    /**
     * US-308: 查询一个角色的完整继承链(self + ancestors).
     */
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @GetMapping("/roles/{id}/inheritance")
    public Map<String, Object> inheritanceChain(@PathVariable UUID id) {
        RoleEntity r = roleRepository.findByIdAndTenantId(id, TenantContext.currentTenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Role 不存在"));
        List<UUID> chain = roleRepository.findSelfAndAncestors(id, TenantContext.currentTenantId());
        List<Map<String, Object>> nodes = chain.stream()
                .map(rid -> roleRepository.findById(rid).orElse(null))
                .filter(Objects::nonNull)
                .map(this::roleDto)
                .toList();
        return Map.of("code", 0, "message", "success",
                "data", Map.of(
                        "role", roleDto(r),
                        "chain", nodes,
                        "depth", nodes.size() - 1));
    }

    // ============================================================
    //  ACL Policies
    // ============================================================

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @GetMapping("/acl")
    public Map<String, Object> listAcl(@RequestParam UUID roleId) {
        return Map.of("code", 0, "message", "success",
                "data", aclRepository.findByRoleIdAndTenantId(roleId, TenantContext.currentTenantId())
                        .stream().map(this::aclDto).toList());
    }

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @PostMapping("/acl")
    @Transactional
    public ResponseEntity<Map<String, Object>> createAcl(@RequestBody @Valid CreateAclRequest req,
            @AuthenticationPrincipal AuthenticatedUser user) {
        roleRepository.findByIdAndTenantId(req.roleId(), TenantContext.currentTenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Role 不存在"));
        AclPolicyEntity p = new AclPolicyEntity();
        p.setId(UUID.randomUUID());
        p.setRoleId(req.roleId());
        AclPolicyEntity.Type type = parseType(req.type());
        p.setType(type);
        p.setSubject(req.subject());
        p.setAction(parseAction(req.action()));
        // FIELD 策略若不指定 action 默认 READ（AclEnforcer 只消费明确 action 的 FIELD 策略），
        // 避免历史上 action=null 的 FIELD 策略既不隐藏读字段也不限制写。
        if (type == AclPolicyEntity.Type.FIELD && p.getAction() == null) {
            p.setAction(AclPolicyEntity.Action.READ);
        }
        if (type == AclPolicyEntity.Type.ACTION && p.getAction() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ACTION 策略必须指定 action");
        }
        applyDataScopeType(p, req.dataScopeType());
        p.setConfigJson(req.config() != null && !req.config().isBlank() ? req.config() : "{}");
        p.setTenantId(TenantContext.currentTenantId());
        p.setCreatedAt(Instant.now());
        AclPolicyEntity saved = aclRepository.save(p);
        auditService.log(TenantContext.currentTenantId(), actorId(user), actorName(user),
                "acl.policy.create", "acl.policy", saved.getId().toString(),
                auditPayload("role_id", req.roleId(), "type", p.getType(), "subject", req.subject(),
                        "action", p.getAction(), "data_scope_type", p.getDataScopeType(),
                        "config", req.config()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("code", 0, "message", "success", "data", aclDto(saved)));
    }

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @PutMapping("/acl/{id}")
    @Transactional
    public Map<String, Object> updateAcl(@PathVariable UUID id, @RequestBody UpdateAclRequest req,
            @AuthenticationPrincipal AuthenticatedUser user) {
        AclPolicyEntity p = aclRepository.findByIdAndTenantId(id, TenantContext.currentTenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "ACL 不存在"));
        Map<String, Object> before = aclDto(p);
        if (req.config() != null) p.setConfigJson(req.config());
        if (req.action() != null) p.setAction(parseAction(req.action()));
        if (p.getType() == AclPolicyEntity.Type.FIELD && p.getAction() == null) {
            p.setAction(AclPolicyEntity.Action.READ);
        }
        if (p.getType() == AclPolicyEntity.Type.ACTION && p.getAction() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ACTION 策略必须指定 action");
        }
        applyDataScopeType(p, req.dataScopeType());
        AclPolicyEntity saved = aclRepository.save(p);
        auditService.log(TenantContext.currentTenantId(), actorId(user), actorName(user),
                "acl.policy.update", "acl.policy", id.toString(),
                auditPayload("before", before, "after", aclDto(saved)));
        return Map.of("code", 0, "message", "success", "data", aclDto(saved));
    }

    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @DeleteMapping("/acl/{id}")
    @Transactional
    public Map<String, Object> deleteAcl(@PathVariable UUID id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        AclPolicyEntity p = aclRepository.findByIdAndTenantId(id, TenantContext.currentTenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "ACL 不存在"));
        Map<String, Object> before = aclDto(p);
        aclRepository.deleteById(id);
        auditService.log(TenantContext.currentTenantId(), actorId(user), actorName(user),
                "acl.policy.delete", "acl.policy", id.toString(),
                auditPayload("before", before));
        return Map.of("code", 0, "message", "deleted");
    }

    // ============================================================
    //  helpers
    // ============================================================

    private static Object actorId(AuthenticatedUser user) {
        return user != null && user.userId() != null ? user.userId().toString() : "anonymous";
    }

    private static String actorName(AuthenticatedUser user) {
        return user != null && user.username() != null ? user.username() : "system";
    }

    private static AclPolicyEntity.Type parseType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "type 不能为空");
        }
        try {
            return AclPolicyEntity.Type.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法的 ACL type: " + raw);
        }
    }

    private static AclPolicyEntity.Action parseAction(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return AclPolicyEntity.Action.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法的 ACL action: " + raw);
        }
    }

    /** 构建允许 null 值的审计 payload（Map.of 不允许 null）。 */
    private static Map<String, Object> auditPayload(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private Map<String, Object> roleDto(RoleEntity r) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", r.getId().toString());
        dto.put("name", r.getName());
        dto.put("description", r.getDescription() != null ? r.getDescription() : "");
        dto.put("tenant_id", r.getTenantId());
        dto.put("parent_role_id", r.getParentRoleId() != null ? r.getParentRoleId().toString() : null);
        dto.put("created_at", r.getCreatedAt().toString());
        return dto;
    }

    private Map<String, Object> toTreeNode(RoleEntity r, Map<UUID, List<RoleEntity>> byParent) {
        Map<String, Object> node = new LinkedHashMap<>(roleDto(r));
        List<RoleEntity> children = byParent.getOrDefault(r.getId(), List.of());
        if (!children.isEmpty()) {
            node.put("children", children.stream()
                    .map(c -> toTreeNode(c, byParent))
                    .toList());
        }
        return node;
    }

    private Map<String, Object> aclDto(AclPolicyEntity p) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", p.getId().toString());
        dto.put("role_id", p.getRoleId().toString());
        dto.put("type", p.getType().name());
        dto.put("subject", p.getSubject());
        dto.put("action", p.getAction() != null ? p.getAction().name() : null);
        dto.put("config_json", p.getConfigJson());
        dto.put("data_scope_type", p.getDataScopeType() != null ? p.getDataScopeType().name() : "ALL");
        dto.put("tenant_id", p.getTenantId());
        dto.put("created_at", p.getCreatedAt().toString());
        return dto;
    }

    /**
     * 检查「把 role 设为 candidate 的 parent」是否形成循环。
     * 即:role 不能是自己的祖先。
     */
    private void assertNoCycle(UUID roleId, UUID candidateParentId) {
        if (roleId.equals(candidateParentId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "不能将自己设为 parent(自引用)");
        }
        // candidateParent 的祖先中不能包含 roleId
        List<UUID> ancestors = roleRepository.findSelfAndAncestors(candidateParentId, TenantContext.currentTenantId());
        if (ancestors.contains(roleId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "parent_role_id 形成循环:目标 parent 已是当前 role 的后代");
        }
    }

    public record CreateRoleRequest(
            @NotBlank String name,
            String description,
            @JsonProperty("parent_role_id") UUID parentRoleId
    ) {}

    public record UpdateRoleRequest(
            String name,
            String description,
            @JsonProperty("parent_role_id") UUID parentRoleId
    ) {}

    public record CreateAclRequest(
            UUID roleId,
            @NotBlank String type,
            @NotBlank String subject,
            String action,
            String config,
            @JsonProperty("data_scope_type") String dataScopeType
    ) {}

    public record UpdateAclRequest(String action, String config,
                                   @JsonProperty("data_scope_type") String dataScopeType) {}

    /**
     * R8：CUSTOM 数据范围当前**没有实现**（字段无写入点、前端无配置）。
     * 写入路径直接拒绝，避免"配了 CUSTOM → 全量被拒"的隐性故障；
     * 库中已存在的 CUSTOM 策略由 {@link AclScopeAuditRunner} 启动告警。
     */
    private void applyDataScopeType(AclPolicyEntity p, String raw) {
        if (raw == null || raw.isBlank()) return;
        String v = raw.trim().toUpperCase();
        if ("CUSTOM".equals(v)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "自定义数据范围（CUSTOM）暂不支持");
        }
        try {
            p.setDataScopeType(AclPolicyEntity.DataScopeType.valueOf(v));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "非法的 data_scope_type: " + raw);
        }
    }

    /** 管理端可见的"不支持的数据范围"清单（不静默拒全量）。 */
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    @GetMapping("/acl/unsupported")
    public Map<String, Object> unsupportedScopes() {
        List<Map<String, Object>> rows = aclRepository
                .findByTenantId(TenantContext.currentTenantId()).stream()
                .filter(p -> p.getDataScopeType() == AclPolicyEntity.DataScopeType.CUSTOM)
                .map(p -> Map.<String, Object>of(
                        "id", p.getId().toString(),
                        "roleId", p.getRoleId().toString(),
                        "subject", p.getSubject() == null ? "" : p.getSubject(),
                        "reason", "CUSTOM 数据范围暂不支持（当前按拒绝处理）"))
                .toList();
        return Map.of("code", 0, "message", "success",
                "data", Map.of("unsupportedScopes", rows));
    }
}
