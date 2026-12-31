package com.nocobase.approval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;
import com.nocobase.auth.UserEntity;
import com.nocobase.auth.UserRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 审批中心 API（E2 + 企业可用性闭环：业务绑定、表单字段定义、选人、业务台账导出）。
 */
@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Approvals", description = "审批单据与审批中心")
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvalService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final org.springframework.beans.factory.ObjectProvider<com.nocobase.meta.CollectionController> collectionControllerProvider;

    public ApprovalController(ApprovalService approvalService,
                              UserRepository userRepository,
                              org.springframework.beans.factory.ObjectProvider<com.nocobase.meta.CollectionController> collectionControllerProvider) {
        this.approvalService = approvalService;
        this.userRepository = userRepository;
        this.collectionControllerProvider = collectionControllerProvider;
    }

    @GetMapping("/templates")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> templates(@AuthenticationPrincipal AuthenticatedUser user) {
        List<Map<String, Object>> data = new ArrayList<>();
        for (ApprovalTemplateEntity t : approvalService.templates(user.tenantId())) {
            if (!t.isEnabled()) continue;
            data.add(toTemplateDto(t));
        }
        return Map.of("code", 0, "message", "success", "data", data);
    }

    @PostMapping("/templates/from-preset")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN) or hasAuthority('workflow:write')")
    public Map<String, Object> fromPreset(@RequestBody FromPresetRequest req,
                                          @AuthenticationPrincipal AuthenticatedUser user) {
        ApprovalTemplateEntity t = approvalService.createFromPreset(
                user.tenantId(), user.userId(), req.name(), req.category(),
                req.levels() == null ? 1 : req.levels(), req.approverType(), req.assignee(),
                req.externalProcessCode(), req.externalConfig() == null ? null : req.externalConfig().toString(),
                req.bindCollection(), req.statusField(), serialize(req.fields()), req.approvalKind());
        return Map.of("code", 0, "message", "success",
                "data", Map.of("id", t.getId().toString(), "workflowId", t.getWorkflowId().toString()));
    }

    @PatchMapping("/templates/{id}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> updateTemplate(@PathVariable UUID id,
                                              @RequestBody UpdateTemplateRequest req,
                                              @AuthenticationPrincipal AuthenticatedUser user) {
        ApprovalTemplateEntity t = approvalService.updateTemplateConfig(
                user.tenantId(), id, req.bindCollection(), req.statusField(), serialize(req.fields()), req.enabled());
        return Map.of("code", 0, "message", "success", "data", toTemplateDto(t));
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> submit(@RequestBody SubmitRequest req,
                                      @AuthenticationPrincipal AuthenticatedUser user) {
        Map<String, Object> form = req.formData() != null ? new HashMap<>(req.formData()) : new HashMap<>();
        if (req.bizRecordId() != null && !req.bizRecordId().isBlank()) {
            form.put("bizRecordId", req.bizRecordId());
        }
        Map<String, Object> data = approvalService.submit(
                user.tenantId(), user.userId(), req.templateId(), form, req.ccUserIds());
        return Map.of("code", 0, "message", "success", "data", data);
    }

    @GetMapping("/mine")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> mine(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", approvalService.listMine(user.tenantId(), user.userId()));
    }

    @GetMapping("/todo")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> todo(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", approvalService.listTodo(user.tenantId(), user.userId()));
    }

    @GetMapping("/cc")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> cc(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", approvalService.listCc(user.tenantId(), user.userId()));
    }

    /** 全员可用的选人通讯录（抄送人/指定审批人选择器），不泄露手机号。 */
    @GetMapping("/assignees")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> assignees(@RequestParam(required = false) String keyword,
                                         @AuthenticationPrincipal AuthenticatedUser user) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (UserEntity u : userRepository.findByTenantIdOrderByCreatedAtDesc(user.tenantId())) {
            if (!u.isEnabled() || "RESIGNED".equals(u.getStatus()) || "DISABLED".equals(u.getStatus())) continue;
            String name = u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername();
            if (keyword != null && !keyword.isBlank()
                    && !name.toLowerCase().contains(keyword.toLowerCase())
                    && !u.getUsername().toLowerCase().contains(keyword.toLowerCase())) continue;
            Map<String, Object> m = new HashMap<>();
            m.put("id", u.getId().toString());
            m.put("name", name);
            m.put("username", u.getUsername());
            m.put("managerId", u.getManagerId() != null ? u.getManagerId().toString() : null);
            list.add(m);
        }
        if (list.size() > 200) list = list.subList(0, 200);
        return Map.of("code", 0, "message", "success", "data", list);
    }

    /** 台账导出走集合统一 ACL、数据范围、行策略和字段过滤链路。 */
    @GetMapping("/ledger/{collection}/export")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<String> exportLedger(@PathVariable String collection,
                                               @AuthenticationPrincipal AuthenticatedUser user) {
        com.nocobase.meta.CollectionController collections = collectionControllerProvider.getIfAvailable();
        if (collections == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "集合服务不可用");
        return collections.exportCsv(collection, 1000, user);
    }

    @PostMapping("/{id}/external-push/retry")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> retryExternalPush(@PathVariable UUID id,
                                                  @AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", approvalService.retryExternalPush(user.tenantId(), id));
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> detail(@PathVariable UUID id,
                                      @AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", approvalService.detail(user.tenantId(), id, user.userId()));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> cancel(@PathVariable UUID id,
                                      @AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("code", 0, "message", "success",
                "data", approvalService.cancel(user.tenantId(), id, user.userId()));
    }

    @DeleteMapping("/templates/{id}")
    @PreAuthorize("hasRole(T(com.nocobase.auth.RoleName).ADMIN)")
    public Map<String, Object> disableTemplate(@PathVariable UUID id,
                                               @AuthenticationPrincipal AuthenticatedUser user) {
        ApprovalTemplateEntity t = approvalService.updateTemplateConfig(
                user.tenantId(), id, null, null, null, false);
        return Map.of("code", 0, "message", "success", "data", Map.of("id", t.getId().toString(), "enabled", false));
    }

    private Map<String, Object> toTemplateDto(ApprovalTemplateEntity t) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", t.getId().toString());
        m.put("name", t.getName());
        m.put("icon", t.getIcon() == null ? "" : t.getIcon());
        m.put("category", t.getCategory() == null ? "" : t.getCategory());
        m.put("formId", t.getFormId() == null ? "" : t.getFormId());
        m.put("approverType", t.getApproverType());
        m.put("bindCollection", t.getBindCollection());
        m.put("statusField", t.getStatusField());
        m.put("approvalKind", t.getApprovalKind());
        m.put("fields", parseFields(t.getFieldsJson()));
        m.put("enabled", t.isEnabled());
        return m;
    }

    private List<Object> parseFields(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<Object>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String serialize(Object o) {
        if (o == null) return null;
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }

    public record SubmitRequest(UUID templateId, Map<String, Object> formData,
                                List<UUID> ccUserIds, String bizRecordId) {}

    public record FromPresetRequest(String name, String category, Integer levels,
                                    String approverType, String assignee,
                                    String externalProcessCode, Map<String, Object> externalConfig,
                                    String bindCollection, String statusField,
                                    List<Map<String, Object>> fields, String approvalKind) {}

    public record UpdateTemplateRequest(String bindCollection, String statusField,
                                        List<Map<String, Object>> fields, Boolean enabled) {}
}
