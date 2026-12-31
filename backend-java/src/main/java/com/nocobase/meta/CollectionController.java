package com.nocobase.meta;

import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;
import com.nocobase.event.RecordChangeEvent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * Collection REST API — Week 7 扩展支持修改表(US-005).
 */
@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Collections", description = "数据模型")
@RequestMapping("/api/collections")
public class CollectionController {

    private static final Logger log = LoggerFactory.getLogger(CollectionController.class);

    private final CollectionService service;
    private final AsyncMigrationService migrationService;
    private final MigrationJobRepository jobRepository;
    private final com.nocobase.auth.AclEnforcer aclEnforcer;
    private final com.nocobase.audit.AuditService auditService;
    private final com.nocobase.acl.RowAclService rowAclService;
    private final com.nocobase.auth.RoleRepository roleRepository;
    /** Week 41 D4a:事件发布器(AFTER_COMMIT 阶段发布 RecordChangeEvent)。 */
    private final ApplicationEventPublisher eventPublisher;
    /** Week 41 D2:关联字段展开器 — 把 belongsTo/hasMany 替换为 {id, title}。 */
    private final RelationResolver relationResolver;
    /** US-007:JSON Schema 导入器。 */
    private final JsonSchemaImporter jsonSchemaImporter;
    /** PHASE10: Excel / PDF 文件导出编排（内部调 Python）。 */
    private final com.nocobase.export.ExportFileService exportFileService;

    public CollectionController(
            CollectionService service,
            AsyncMigrationService migrationService,
            MigrationJobRepository jobRepository,
            com.nocobase.auth.AclEnforcer aclEnforcer,
            com.nocobase.audit.AuditService auditService,
            com.nocobase.acl.RowAclService rowAclService,
            com.nocobase.auth.RoleRepository roleRepository,
            ApplicationEventPublisher eventPublisher,
            RelationResolver relationResolver,
            JsonSchemaImporter jsonSchemaImporter,
            com.nocobase.export.ExportFileService exportFileService
    ) {
        this.service = service;
        this.migrationService = migrationService;
        this.jobRepository = jobRepository;
        this.aclEnforcer = aclEnforcer;
        this.auditService = auditService;
        this.rowAclService = rowAclService;
        this.roleRepository = roleRepository;
        this.eventPublisher = eventPublisher;
        this.relationResolver = relationResolver;
        this.jsonSchemaImporter = jsonSchemaImporter;
        this.exportFileService = exportFileService;
    }

    /** 构建 RowAclService.Principal(从当前认证用户). */
    private com.nocobase.acl.RowAclService.Principal rowAclPrincipal(
            com.nocobase.auth.JwtAuthFilter.AuthenticatedUser user) {
        java.util.List<String> roles = roleRepository.findRoleNamesByUserId(
                user.userId(), user.tenantId());
        return new com.nocobase.acl.RowAclService.Principal(
                user.userId().toString(), roles);
    }

    /**
     * R1c：用已解析的 scope 计划做记录级判定；不通过 → 404。
     * 批量端点必须先 parse 一次 plan，再循环调用本方法（避免 N 次策略查询）。
     */
    private void assertInScope(com.nocobase.auth.AclEnforcer.ScopePlan plan,
                               Map<String, Object> record) {
        if (record == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        if (plan == null || plan.isAll()) return;
        if (aclEnforcer.filterInScope(plan, List.of(record)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
    }

    /**
     * A0-2：完整记录操作校验。必须在任何写入前同时验证集合 ACL、数据范围与 ROW ACL。
     */
    private Map<String, Object> assertRecordAccess(
            String collection, String id, AuthenticatedUser user,
            com.nocobase.auth.AclPolicyEntity.Action action,
            com.nocobase.auth.AclEnforcer.ScopePlan scope) {
        Map<String, Object> record = service.getRecord(collection, id, user.tenantId());
        assertInScope(scope, record);
        boolean allowed = switch (action) {
            case READ -> rowAclService.evaluateRead(user.tenantId(), collection, record,
                    rowAclPrincipal(user));
            case UPDATE -> rowAclService.evaluateUpdate(user.tenantId(), collection, record,
                    rowAclPrincipal(user));
            case DELETE -> rowAclService.evaluateDelete(user.tenantId(), collection, record,
                    rowAclPrincipal(user));
            default -> false;
        };
        if (!allowed) {
            // 记录存在性统一 404，避免 ROW ACL 成为枚举 oracle。
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        return record;
    }

    /**
     * Week 41 D2:取 collection 的字段定义(供关联展开用)。
     * 解析失败返回 null,让上层跳过 expandRelations(不阻断主流程)。
     */
    private List<FieldDef> fieldsOf(String collectionName) {
        try {
            return service.parseFields(service.get(collectionName));
        } catch (Exception e) {
            return null;
        }
    }

    // ============================================================
    //  Collection CRUD
    // ============================================================

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody @Valid CreateCollectionRequest request,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        CollectionMetaEntity meta = service.create(
                request.name(), request.title(), request.description(),
                request.fields(), user.tenantId(), user.userId());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "code", 0, "message", "success",
                "data", toDto(meta)
        ));
    }

    /**
     * US-007: 从 JSON Schema 导入并创建 Collection。
     *
     * <p>请求体: {@code {"name": "...", "title": "...", "description": "...", "schema": {...}}}
     * <p>流程: 解析 schema → 校验字段 → 检测重名冲突 → 建表 + 写入 meta。
     * 任一步失败整体回滚(service.create 带 @Transactional)。
     */
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/import-schema")
    public ResponseEntity<Map<String, Object>> importFromSchema(
            @RequestBody @Valid ImportSchemaRequest request,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        List<FieldDef> fields = jsonSchemaImporter.importFields(request.schema());
        if (fields.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "schema 未解析出任何字段");
        }
        // 字段重名检测(同一 schema 内)
        Set<String> seen = new java.util.HashSet<>();
        for (FieldDef f : fields) {
            if (!seen.add(f.name())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "schema 中存在重复字段名: " + f.name());
            }
        }
        CollectionMetaEntity meta = service.create(
                request.name(), request.title(), request.description(),
                fields, user.tenantId(), user.userId());
        Map<String, Object> dto = toDto(meta);
        dto.put("fields", fields);
        dto.put("importedFieldCount", fields.size());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "code", 0, "message", "success",
                "data", dto
        ));
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public Map<String, Object> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of(
                "code", 0, "message", "success",
                "data", service.list(user.tenantId()).stream().map(this::toDto).toList()
        );
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}")
    public Map<String, Object> get(@PathVariable String name,
                                   @AuthenticationPrincipal AuthenticatedUser user) {
        CollectionMetaEntity meta = service.get(name, user.tenantId());
        Map<String, Object> dto = toDto(meta);
        dto.put("fields", service.parseFields(meta));
        return Map.of("code", 0, "message", "success", "data", dto);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/{name}")
    public Map<String, Object> update(
            @PathVariable String name,
            @RequestBody UpdateCollectionRequest request,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        CollectionMetaEntity meta = service.updateMeta(name, request.title(), request.description(), user.tenantId());
        return Map.of("code", 0, "message", "success", "data", toDto(meta));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/{name}")
    public Map<String, Object> delete(
            @PathVariable String name,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        // Week 41 B3:真正删元数据 + 物理表,不再只是"mark only"
        boolean deleted = service.deleteMeta(name, user.tenantId());
        return Map.of("code", 0, "message", deleted ? "deleted" : "idempotent (already deleted)",
                "data", Map.of("name", name));
    }

    // ============================================================
    //  Fields 管理(US-005 修改表)
    // ============================================================

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/{name}/fields")
    public ResponseEntity<Map<String, Object>> addField(
            @PathVariable String name,
            @RequestBody @Valid FieldDef field,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        UUID jobId = service.addField(name, field, user.tenantId(), user.userId());
        return buildMutationResponse("add_field", field.name(), jobId);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/{name}/fields/{fieldName}")
    public ResponseEntity<Map<String, Object>> removeField(
            @PathVariable String name,
            @PathVariable String fieldName,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        UUID jobId = service.removeField(name, fieldName, user.tenantId(), user.userId());
        return buildMutationResponse("drop_field", fieldName, jobId);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/{name}/fields/{fieldName}")
    public ResponseEntity<Map<String, Object>> renameField(
            @PathVariable String name,
            @PathVariable String fieldName,
            @RequestBody @Valid RenameFieldRequest request,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        UUID jobId = service.renameField(name, fieldName, request.newName(), user.tenantId(), user.userId());
        return buildMutationResponse("rename_field", fieldName + "→" + request.newName(), jobId);
    }

    /**
     * 查 migration job 状态(异步任务轮询).
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/_jobs/{jobId}")
    public Map<String, Object> getJob(
            @PathVariable UUID jobId,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        MigrationJobEntity job = migrationService.getJob(jobId);
        if (job == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "job 不存在");
        }
        // 多租户隔离:本端点此前既无鉴权也无租户校验(同文件其余端点均有),
        // 任何拿到 jobId 的人都能读取他租户的迁移任务详情与错误信息 —— 越权读取。
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未认证");
        }
        if (!job.getTenantId().equals(user.tenantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该任务");
        }
        return Map.of("code", 0, "message", "success", "data", Map.of(
                "id", job.getId().toString(),
                "collection", job.getCollectionName(),
                "operation", job.getOperation().name(),
                "status", job.getStatus().name(),
                "error", job.getErrorMessage() != null ? job.getErrorMessage() : "",
                "created_at", job.getCreatedAt().toString(),
                "started_at", job.getStartedAt() != null ? job.getStartedAt().toString() : null,
                "finished_at", job.getFinishedAt() != null ? job.getFinishedAt().toString() : null
        ));
    }

    private ResponseEntity<Map<String, Object>> buildMutationResponse(String op, String target, UUID jobId) {
        if (jobId == null) {
            // 同步成功
            return ResponseEntity.ok(Map.of(
                    "code", 0, "message", "同步成功",
                    "data", Map.of("async", false, "operation", op, "target", target)
            ));
        } else {
            // 转异步
            return ResponseEntity.accepted().body(Map.of(
                    "code", 0, "message", "已转为异步迁移",
                    "data", Map.of(
                            "async", true,
                            "operation", op,
                            "target", target,
                            "job_id", jobId.toString(),
                            "poll_url", "/api/collections/_jobs/" + jobId
                    )
            ));
        }
    }

    // ============================================================
    //  Records(Week 5 已实现)
    // ============================================================

    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{name}/records")
    public ResponseEntity<Map<String, Object>> createRecord(
            @PathVariable String name,
            @RequestBody Map<String, Object> data,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.CREATE);
        // Week 17: 按 action=CREATE 精确检查(支持"创建后可改"场景)
        aclEnforcer.assertCanWriteFields(user.userId(), user.tenantId(), name, data,
                com.nocobase.auth.AclPolicyEntity.Action.CREATE);
        UUID id = service.insertRecord(name, data, user.tenantId(), user.userId());
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "CREATE", name, id.toString(), data);
        // Week 41 D4a:发布记录创建事件(供 WorkflowTriggerListener 消费)
        // 注意:目前 controller 无 @Transactional,事件同步发。
        // 事务集成(AFTER_COMMIT)在 G2(D6)收尾时一并处理。
        eventPublisher.publishEvent(new RecordChangeEvent(
                RecordChangeEvent.ChangeType.CREATE, name, id.toString(), data,
                user.tenantId(), user.userId()));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "code", 0, "message", "success",
                "data", Map.of("id", id.toString(), "extra", data)
        ));
    }

    // ============================================================
    //  P1 批量编辑:三路由(批量插入/批量更新/批量删除)
    //
    //  CollectionService 已实现 batchInsert/batchUpdate/batchDelete,
    //  修复前 Controller 层无对外端点,前端批量编辑无法调用(假完成)。
    //  语义与单条端点对齐:走 AclEnforcer 操作级鉴权 + 审计留痕。
    // ============================================================

    /** P1:批量插入。请求体 {@code List<Map<String,Object>>} 每条为一条记录。 */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{name}/records/batch")
    public Map<String, Object> batchCreateRecords(
            @PathVariable String name,
            @RequestBody List<Map<String, Object>> data,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.CREATE);
        if (data == null || data.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量插入 body 不能为空");
        }
        // 与单条 createRecord 对齐:逐条做字段级写权限检查
        for (Map<String, Object> record : data) {
            aclEnforcer.assertCanWriteFields(user.userId(), user.tenantId(), name, record,
                    com.nocobase.auth.AclPolicyEntity.Action.CREATE);
        }
        int count = service.batchInsert(name, data, user.tenantId(), user.userId());
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "BATCH_CREATE", name, String.valueOf(count), Map.of("count", count));
        return Map.of("code", 0, "message", "success", "data", Map.of("created", count));
    }

    /** P1:批量更新。请求体 {@code List<BatchUpdateItem>} 每项含 id + data。 */
    @org.springframework.transaction.annotation.Transactional
    @PreAuthorize("isAuthenticated()")
    @PutMapping("/{name}/records/batch")
    public Map<String, Object> batchUpdateRecords(
            @PathVariable String name,
            @RequestBody List<CollectionService.BatchUpdateItem> items,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.UPDATE);
        if (items == null || items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量更新 body 不能为空");
        }
        // 字段级校验 + 整批预检：任何失败时 service 尚未开始写入。
        for (CollectionService.BatchUpdateItem item : items) {
            aclEnforcer.assertCanWriteFields(user.userId(), user.tenantId(), name, item.data(),
                    com.nocobase.auth.AclPolicyEntity.Action.UPDATE);
        }
        com.nocobase.auth.AclEnforcer.ScopePlan updateScope =
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId());
        com.nocobase.acl.RowAclService.Principal principal = rowAclPrincipal(user);
        for (CollectionService.BatchUpdateItem item : items) {
            Map<String, Object> record = service.getRecord(name, item.id(), user.tenantId());
            assertInScope(updateScope, record);
            if (!rowAclService.evaluateUpdate(user.tenantId(), name, record, principal)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
            }
        }
        List<String> updated = service.batchUpdate(name, items, user.tenantId(), user.userId());
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "BATCH_UPDATE", name, String.valueOf(updated.size()),
                Map.of("updated", updated));
        return Map.of("code", 0, "message", "success",
                "data", Map.of("updated", updated, "count", updated.size()));
    }

    /** P1:批量删除。请求体 {@code List<String>} 为记录 id 列表。 */
    @org.springframework.transaction.annotation.Transactional
    @PreAuthorize("isAuthenticated()")
    @DeleteMapping("/{name}/records/batch")
    public Map<String, Object> batchDeleteRecords(
            @PathVariable String name,
            @RequestBody List<String> ids,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.DELETE);
        if (ids == null || ids.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量删除 body 不能为空");
        }
        // A0-2：完整预检数据范围和 ROW delete policy，随后才执行整批写操作。
        com.nocobase.auth.AclEnforcer.ScopePlan deleteScope =
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId());
        com.nocobase.acl.RowAclService.Principal principal = rowAclPrincipal(user);
        for (String id : ids) {
            Map<String, Object> record = service.getRecord(name, id, user.tenantId());
            assertInScope(deleteScope, record);
            if (!rowAclService.evaluateDelete(user.tenantId(), name, record, principal)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
            }
        }
        int count = service.batchDelete(name, ids, user.tenantId(), user.userId());
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "BATCH_DELETE", name, String.valueOf(count), Map.of("count", count));
        return Map.of("code", 0, "message", "success", "data", Map.of("deleted", count));
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/records")
    public Map<String, Object> listRecords(
            @PathVariable String name,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String filter,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);
        // Week 17: 解析 filter query string 为 FilterRule 列表
        List<com.nocobase.meta.CollectionService.FilterRule> filters = parseFilters(filter);
        // T1.3：数据范围 SQL 下推（SELF/DEPT）+ 行级策略存在时放大取数窗口，
        // 避免"先 LIMIT 再过滤"导致分页口径失真（P2-7 的核心问题）。
        com.nocobase.auth.AclEnforcer.DataScopePlan scopePlan =
                aclEnforcer.resolveDataScopePlan(user.userId(), user.tenantId(), "created_by");
        boolean rowPolicies = rowAclService.hasPolicies(user.tenantId(), name, "read");
        boolean needsWiderWindow = rowPolicies || scopePlan.predicate() != null || scopePlan.customFallback();
        int fetchLimit = needsWiderWindow ? Math.min(limit * 5, 500) : limit;
        List<Map<String, Object>> records = scopePlan.predicate() == null
                ? service.listRecords(name, user.tenantId(), fetchLimit, sort, filters)
                : service.listRecords(name, user.tenantId(), fetchLimit, sort, filters,
                        scopePlan.predicate().sql(), scopePlan.predicate().params());
        // Week 41 D2:展开 belongsTo/hasMany 关联字段为 {id, title}
        List<FieldDef> fields = fieldsOf(name);
        if (fields != null && !fields.isEmpty()) {
            for (Map<String, Object> r : records) {
                relationResolver.expandRelations(fields, r, user.tenantId());
            }
        }
        // B7/T1.3：SELF/DEPT 已在 SQL 下推；仅 CUSTOM 保留内存判定。
        // 必须先在字段裁剪前执行 ROW 策略，因为表达式可能依赖被隐藏字段。
        if (scopePlan.customFallback()) {
            log.warn("[acl] collection={} 使用 CUSTOM data_scope，无法下推 SQL，采用内存过滤"
                    + "（分页结果可能少于 limit）", name);
            records = aclEnforcer.filterRecordsByDataScope(
                    user.userId(), user.tenantId(), name, records);
        }
        records = rowAclService.filterReadable(
                user.tenantId(), name, records, rowAclPrincipal(user));
        records = records.stream()
                .map(r -> aclEnforcer.filterRecord(user.userId(), user.tenantId(), name, r))
                .toList();
        // 放大取数后截断到请求的 limit
        if (records.size() > limit) {
            records = new java.util.ArrayList<>(records.subList(0, limit));
        }
        // D14：把隐性行为显性化 —— 前端仅在结果少于 limit 时提示"部分记录未展示"
        return Map.of(
                "code", 0, "message", "success",
                "data", records,
                "dataScopeFiltered", needsWiderWindow
        );
    }

    /** 企业列表页服务端分页 + 关键字检索（权限、数据范围、行策略与字段裁剪口径完全一致）。 */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/records/page")
    public Map<String, Object> listRecordsPage(
            @PathVariable String name,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String filter,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);
        List<com.nocobase.meta.CollectionService.FilterRule> filters = parseFilters(filter);
        com.nocobase.auth.AclEnforcer.DataScopePlan scopePlan =
                aclEnforcer.resolveDataScopePlan(user.userId(), user.tenantId(), "created_by");

        List<FieldDef> fields = service.parseFields(service.get(name, user.tenantId()));
        // 注意：AclEnforcer.filterReadableFields 历史命名有误导，实际返回 hidden（不可读）字段集合，null 表示全部可读。
        Set<String> hiddenFields = aclEnforcer.filterReadableFields(user.userId(), user.tenantId(), name);
        Set<String> readableFields = new java.util.HashSet<>();
        Set<String> searchable = new java.util.HashSet<>();
        Map<String, String> fieldTypes = new java.util.HashMap<>();
        fieldTypes.put("created_at", "datetime");
        fieldTypes.put("updated_at", "datetime");
        for (FieldDef field : fields) {
            if (hiddenFields == null || !hiddenFields.contains(field.name())) {
                readableFields.add(field.name());
                fieldTypes.put(field.name(), field.type());
            }
        }
        readableFields.addAll(Set.of("id", "created_by", "updated_by", "created_at", "updated_at"));
        searchable.addAll(readableFields);
        for (String ruleField : filters.stream().map(CollectionService.FilterRule::field).distinct().toList()) {
            if (!readableFields.contains(ruleField)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "筛选字段不存在或不可读: " + ruleField);
            }
        }
        String needle = keyword == null ? "" : keyword.trim().toLowerCase(java.util.Locale.ROOT);
        if (needle.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关键字最长 200 个字符");
        }
        Comparator<Map<String, Object>> comparator = recordComparator(sort, readableFields, fieldTypes);
        int safeSize = Math.max(1, Math.min(pageSize, 200));
        int safePage = Math.max(1, page);
        int skipped;
        try {
            skipped = Math.multiplyExact(safePage - 1, safeSize);
        } catch (ArithmeticException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "页码超出范围");
        }
        List<Map<String, Object>> visible = new ArrayList<>();
        String cursor = null;
        while (true) {
            List<Map<String, Object>> batch = service.listRecordsPageAfter(name, user.tenantId(), cursor, 500,
                    scopePlan.predicate() == null ? null : scopePlan.predicate().sql(),
                    scopePlan.predicate() == null ? List.of() : scopePlan.predicate().params());
            if (batch.isEmpty()) break;
            Map<String, Object> last = batch.get(batch.size() - 1);
            cursor = last.get("created_at") + "|" + last.get("id");
            for (CollectionService.FilterRule rule : filters) {
                batch = batch.stream().filter(r -> service.matchFilter(r.get(rule.field()), rule)).toList();
            }
            if (!needle.isEmpty()) {
                batch = batch.stream().filter(r -> matchesKeyword(r, searchable, needle)).toList();
            }
            if (scopePlan.customFallback()) {
                batch = aclEnforcer.filterRecordsByDataScope(user.userId(), user.tenantId(), name, batch);
            }
            batch = rowAclService.filterReadable(user.tenantId(), name, batch, rowAclPrincipal(user));
            visible.addAll(batch);
        }
        visible.sort(comparator);
        int from = Math.min(skipped, visible.size());
        int to = Math.min(from + safeSize, visible.size());
        List<Map<String, Object>> pageItems = visible.subList(from, to).stream()
                .map(r -> aclEnforcer.filterRecord(user.userId(), user.tenantId(), name, r)).toList();
        boolean hasNext = visible.size() > skipped + safeSize;
        return Map.of("code", 0, "message", "success", "data", pageItems,
                "total", visible.size(), "hasNext", hasNext, "page", safePage, "pageSize", safeSize);
    }

    private static boolean matchesKeyword(Map<String, Object> record, Set<String> fields, String needle) {
        for (String field : fields) {
            Object value = record.get(field);
            if (value != null && String.valueOf(value).toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static Comparator<Map<String, Object>> recordComparator(
            String sort, Set<String> fields, Map<String, String> fieldTypes) {
        Comparator<Map<String, Object>> result = null;
        if (sort != null && !sort.isBlank()) {
            for (String token : sort.split(",")) {
                String name = token.trim();
                boolean descending = name.startsWith("-");
                if (descending || name.startsWith("+")) name = name.substring(1);
                if (!name.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "排序字段非法");
                }
                if (!fields.contains(name)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "排序字段不存在: " + name);
                }
                String sortField = name;
                String type = fieldTypes.getOrDefault(sortField, "text");
                Comparator<Object> valueOrder = valueComparator(type);
                Comparator<Map<String, Object>> next = (a, b) -> compareNullable(
                        a.get(sortField), b.get(sortField), valueOrder);
                if (descending) next = next.reversed();
                result = result == null ? next : result.thenComparing(next);
            }
        }
        Comparator<Map<String, Object>> cursorOrder = Comparator.comparing(
                (Map<String, Object> r) -> timestampMillis(r.get("created_at")),
                Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(r -> String.valueOf(r.getOrDefault("id", "")));
        return result == null ? cursorOrder : result.thenComparing(cursorOrder);
    }

    private static int compareNullable(Object a, Object b, Comparator<Object> valueOrder) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        int cmp = valueOrder.compare(a, b);
        return cmp != 0 ? cmp : String.valueOf(a).compareTo(String.valueOf(b));
    }

    private static Comparator<Object> valueComparator(String type) {
        return (a, b) -> {
            if (isNumericType(type)) {
                java.math.BigDecimal na = toBigDecimal(a);
                java.math.BigDecimal nb = toBigDecimal(b);
                if (na != null && nb != null) return na.compareTo(nb);
            } else if (isTemporalType(type)) {
                Long ta = timestampMillis(a);
                Long tb = timestampMillis(b);
                if (ta != null && tb != null) return Long.compare(ta, tb);
            } else if (a instanceof Boolean ba && b instanceof Boolean bb) {
                return Boolean.compare(ba, bb);
            }
            return String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
        };
    }

    private static boolean isNumericType(String type) {
        return Set.of("number", "currency", "percent", "duration", "rating", "autonumber").contains(type);
    }

    private static boolean isTemporalType(String type) {
        return Set.of("date", "datetime", "createdTime", "lastModifiedTime").contains(type);
    }

    private static java.math.BigDecimal toBigDecimal(Object value) {
        if (value instanceof Number n) return new java.math.BigDecimal(n.toString());
        try {
            return new java.math.BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long timestampMillis(Object value) {
        if (value == null) return null;
        if (value instanceof java.time.Instant instant) return instant.toEpochMilli();
        if (value instanceof java.time.OffsetDateTime odt) return odt.toInstant().toEpochMilli();
        if (value instanceof java.time.ZonedDateTime zdt) return zdt.toInstant().toEpochMilli();
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        }
        if (value instanceof java.time.LocalDate ld) {
            return ld.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
        }
        if (value instanceof java.util.Date date) return date.getTime();
        if (value instanceof Number n) return n.longValue();
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || "null".equals(text)) return null;
        try {
            return java.time.Instant.parse(text).toEpochMilli();
        } catch (java.time.format.DateTimeParseException ignored) {
            try {
                return java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli();
            } catch (java.time.format.DateTimeParseException ignored2) {
                try {
                    return java.time.LocalDate.parse(text).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
                } catch (java.time.format.DateTimeParseException ignored3) {
                    return null;
                }
            }
        }
    }

    /**
     * Week 17: 解析 filter query string。
     *
     * <p>语法:`field1:op1:value1,field2:op2:value2`(逗号分隔多个规则,冒号分隔 field/op/value)
     * <ul>
     *   <li>op 缺省 = eq</li>
     *   <li>value 缺省 = null(配合 empty/notEmpty)</li>
     *   <li>op 白名单:eq/neq/contains/gt/lt/empty/notEmpty</li>
     * </ul>
     *
     * <p>例:`filter=name:contains:Al,age:gt:20,email:empty`
     */
    private List<com.nocobase.meta.CollectionService.FilterRule> parseFilters(String filterStr) {
        if (filterStr == null || filterStr.isBlank()) return List.of();
        Set<String> ops = Set.of("eq", "neq", "contains", "gt", "lt", "empty", "notEmpty");
        List<com.nocobase.meta.CollectionService.FilterRule> out = new ArrayList<>();
        for (String raw : filterStr.split(",")) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split(":", 3);
            if (parts.length < 1 || parts[0].isBlank()) continue;
            String field = parts[0].trim();
            String op = parts.length >= 2 && !parts[1].isBlank() ? parts[1].trim() : "eq";
            Object value = parts.length == 3 ? parts[2] : null;
            if (!ops.contains(op)) continue; // 非法 op 跳过
            if (!field.matches("[a-zA-Z_][a-zA-Z0-9_]*")) continue; // 字段名安全
            out.add(new com.nocobase.meta.CollectionService.FilterRule(field, op, value));
        }
        return out;
    }

    // ============================================================
    //  Week 14.5 P3-3 补完:单条 get / update / delete + ROW ACL 拦截
    // ============================================================

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/records/{id}")
    public Map<String, Object> getRecord(
            @PathVariable String name,
            @PathVariable String id,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);
        Map<String, Object> record = service.getRecord(name, id, user.tenantId());
        // R1b：记录级权限（读取用 404 隐藏存在性）。
        aclEnforcer.assertRecordInScope(user.userId(), user.tenantId(), name, record);
        if (!rowAclService.evaluateRead(user.tenantId(), name, record, rowAclPrincipal(user))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        // Week 41 D2:展开 belongsTo/hasMany 关联字段为 {id, title}
        List<FieldDef> fields = fieldsOf(name);
        if (fields != null && !fields.isEmpty()) {
            relationResolver.expandRelations(fields, record, user.tenantId());
        }
        return Map.of(
                "code", 0, "message", "success",
                "data", aclEnforcer.filterRecord(user.userId(), user.tenantId(), name, record)
        );
    }

    @PreAuthorize("isAuthenticated()")
    @PutMapping("/{name}/records/{id}")
    public Map<String, Object> updateRecord(
            @PathVariable String name,
            @PathVariable String id,
            @RequestBody Map<String, Object> data,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.UPDATE);
        // Week 17: 按 action=UPDATE 精确检查(支持"建表后不能改"场景)
        aclEnforcer.assertCanWriteFields(user.userId(), user.tenantId(), name, data,
                com.nocobase.auth.AclPolicyEntity.Action.UPDATE);
        // A0-2：写入前做集合 ACL、数据范围与 ROW ACL 完整判定。
        Map<String, Object> existing = service.getRecord(name, id, user.tenantId());
        aclEnforcer.assertRecordInScope(user.userId(), user.tenantId(), name, existing);
        if (!rowAclService.evaluateUpdate(user.tenantId(), name, existing, rowAclPrincipal(user))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        boolean ok = service.updateRecord(name, id, data, user.tenantId(), user.userId());
        if (!ok) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在");
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "UPDATE", name, id, Map.of("before", existing, "after", data));
        // Week 41 D4a:发布记录更新事件
        eventPublisher.publishEvent(new RecordChangeEvent(
                RecordChangeEvent.ChangeType.UPDATE, name, id, data,
                user.tenantId(), user.userId()));
        return Map.of("code", 0, "message", "success", "data", Map.of("id", id, "extra", data));
    }

    @PreAuthorize("isAuthenticated()")
    @DeleteMapping("/{name}/records/{id}")
    public Map<String, Object> deleteRecord(
            @PathVariable String name,
            @PathVariable String id,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.DELETE);
        Map<String, Object> existing = service.getRecord(name, id, user.tenantId());
        aclEnforcer.assertRecordInScope(user.userId(), user.tenantId(), name, existing);
        if (!rowAclService.evaluateDelete(user.tenantId(), name, existing, rowAclPrincipal(user))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "ROW ACL 拒绝:不可删除此记录");
        }
        // PHASE125:改用带操作者的重载 —— 删除前写 DELETE 版本(误删可恢复 + 留痕)
        boolean ok = service.deleteRecord(name, id, user.tenantId(), user.userId());
        if (!ok) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在");
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "DELETE", name, id, existing);
        // Week 41 D4a:发布记录删除事件
        eventPublisher.publishEvent(new RecordChangeEvent(
                RecordChangeEvent.ChangeType.DELETE, name, id, null,
                user.tenantId(), user.userId()));
        return Map.of("code", 0, "message", "deleted", "data", Map.of("id", id));
    }

    // ============================================================
    //  PHASE125:回收站(软删除恢复)端点
    //
    //  权限说明:均走 assertCan(DELETE)—— 回收站操作本质属"删除域"的延伸。
    //  此处不叠加 rowAcl 行级过滤:已删记录的归属语义复杂(原行级策略可能已变),
    //  且回收站本身是管理域能力,操作级鉴权 + 审计留痕已满足治理要求。
    // ============================================================

    /** 回收站列表:列出该 collection 已软删的记录(按删除时间倒序)。 */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/recycle")
    public Map<String, Object> listRecycleBin(
            @PathVariable String name,
            @RequestParam(defaultValue = "100") int limit,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.DELETE);
        List<Map<String, Object>> records = service.listDeletedRecords(name, user.tenantId(), limit);
        // A0-2：回收站列表同时执行数据范围与 ROW read 策略，避免暴露已删除记录。
        records = aclEnforcer.filterInScope(
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId()), records);
        records = rowAclService.filterReadable(user.tenantId(), name, records, rowAclPrincipal(user));
        return Map.of("code", 0, "message", "success",
                "data", Map.of("collection", name, "records", records, "total", records.size()));
    }

    /** 恢复回收站中的记录(deleted_at 置空,记录重回业务列表)。 */
    @org.springframework.transaction.annotation.Transactional
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{name}/recycle/{id}/restore")
    public Map<String, Object> restoreRecord(
            @PathVariable String name,
            @PathVariable String id,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.DELETE);
        Map<String, Object> deleted = service.getRecordIncludingDeleted(name, id, user.tenantId());
        aclEnforcer.assertRecordInScope(user.userId(), user.tenantId(), name, deleted);
        if (!rowAclService.evaluateDelete(user.tenantId(), name, deleted, rowAclPrincipal(user))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        boolean ok = service.restoreRecord(name, id, user.tenantId(), user.userId());
        if (!ok) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或未被删除");
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "RESTORE", name, id, null);
        eventPublisher.publishEvent(new RecordChangeEvent(
                RecordChangeEvent.ChangeType.UPDATE, name, id, null,
                user.tenantId(), user.userId()));
        return Map.of("code", 0, "message", "restored", "data", Map.of("id", id));
    }

    /**
     * 彻底删除(物理删除,<strong>不可恢复</strong>),并清理该记录的版本历史。
     */
    @org.springframework.transaction.annotation.Transactional
    @PreAuthorize("isAuthenticated()")
    @DeleteMapping("/{name}/recycle/{id}")
    public Map<String, Object> hardDeleteRecord(
            @PathVariable String name,
            @PathVariable String id,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.DELETE);
        Map<String, Object> deleted = service.getRecordIncludingDeleted(name, id, user.tenantId());
        aclEnforcer.assertRecordInScope(user.userId(), user.tenantId(), name, deleted);
        if (!rowAclService.evaluateDelete(user.tenantId(), name, deleted, rowAclPrincipal(user))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        boolean ok = service.hardDeleteRecord(name, id, user.tenantId());
        if (!ok) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在");
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "PURGE", name, id, null);
        return Map.of("code", 0, "message", "purged", "data", Map.of("id", id));
    }

    /** 清空回收站:物理删除全部已软删记录。 */
    @org.springframework.transaction.annotation.Transactional
    @PreAuthorize("isAuthenticated()")
    @DeleteMapping("/{name}/recycle")
    public Map<String, Object> clearRecycleBin(
            @PathVariable String name,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.DELETE);
        // A0-2：先完整预检回收站所有待清理项；任一 ROW/data-scope 拒绝则零副作用。
        com.nocobase.auth.AclEnforcer.ScopePlan scope =
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId());
        List<Map<String, Object>> deleted = service.listDeletedRecords(name, user.tenantId(), 500);
        com.nocobase.acl.RowAclService.Principal principal = rowAclPrincipal(user);
        for (Map<String, Object> rec : deleted) {
            assertInScope(scope, rec);
            if (!rowAclService.evaluateDelete(user.tenantId(), name, rec, principal)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
            }
        }
        int removed = 0;
        for (Map<String, Object> rec : deleted) {
            Object rid = rec.get("id");
            if (rid != null && service.hardDeleteRecord(name, String.valueOf(rid), user.tenantId())) {
                removed++;
            }
        }
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "PURGE_ALL", name, null, Map.of("removed", removed));
        return Map.of("code", 0, "message", "cleared", "data", Map.of("removed", removed));
    }

    // ============================================================
    //  PHASE125:版本历史端点
    // ============================================================

    /** 版本历史列表(摘要,不含完整快照 —— 避免响应体积过大)。 */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/records/{id}/versions")
    public Map<String, Object> listRecordVersions(
            @PathVariable String name,
            @PathVariable String id,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);
        // A0-2：版本历史也是记录内容，必须通过 READ + scope + ROW read。
        assertRecordAccess(name, id, user, com.nocobase.auth.AclPolicyEntity.Action.READ,
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId()));
        List<Map<String, Object>> versions = service.listRecordVersions(name, id, user.tenantId());
        return Map.of("code", 0, "message", "success",
                "data", Map.of("collection", name, "recordId", id, "versions", versions));
    }

    /** 回滚记录到指定历史版本(回滚动作本身也会留一条 RESTORE 版本)。 */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{name}/records/{id}/versions/{version}/restore")
    public Map<String, Object> restoreRecordVersion(
            @PathVariable String name,
            @PathVariable String id,
            @PathVariable int version,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.UPDATE);
        Map<String, Object> current = service.getRecord(name, id, user.tenantId());
        aclEnforcer.assertRecordInScope(user.userId(), user.tenantId(), name, current);
        if (!rowAclService.evaluateUpdate(user.tenantId(), name, current, rowAclPrincipal(user))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或无权访问");
        }
        boolean ok = service.restoreRecordVersion(name, id, version, user.tenantId(), user.userId());
        if (!ok) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在或回滚失败");
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "RESTORE_VERSION", name, id, Map.of("version", version));
        eventPublisher.publishEvent(new RecordChangeEvent(
                RecordChangeEvent.ChangeType.UPDATE, name, id, null,
                user.tenantId(), user.userId()));
        return Map.of("code", 0, "message", "restored", "data", Map.of("id", id, "version", version));
    }

    // ============================================================
    //  Wave 4 C2: 集合元数据版本管理
    // ============================================================

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/meta-versions")
    public Map<String, Object> listMetaVersions(
            @PathVariable String name,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        return Map.of("code", 0, "data", service.listVersions(name, user.tenantId()));
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/meta-versions/{version}")
    public Map<String, Object> getMetaVersion(
            @PathVariable String name,
            @PathVariable int version,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        return Map.of("code", 0, "data", service.getVersionFields(name, version, user.tenantId()));
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/meta-versions/diff")
    public Map<String, Object> diffMetaVersions(
            @PathVariable String name,
            @RequestParam int from,
            @RequestParam int to,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        return Map.of("code", 0, "data", service.diffVersions(name, from, to, user.tenantId()));
    }

    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{name}/meta-versions/{version}/rollback")
    public Map<String, Object> rollbackMetaVersion(
            @PathVariable String name,
            @PathVariable int version,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.UPDATE);
        service.rollbackToVersion(name, version, user.tenantId(), user.userId());
        auditService.log(user.tenantId(), user.userId(), user.username(),
                "ROLLBACK_META_VERSION", name, null, Map.of("version", version));
        return Map.of("code", 0, "message", "rolled back",
                "data", Map.of("version", version));
    }

    // ============================================================
    //  CSV Import / Export (Week 14.5)
    // ============================================================

    @PreAuthorize("isAuthenticated()")
    @GetMapping(value = "/{name}/export", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<String> exportCsv(
            @PathVariable String name,
            @RequestParam(defaultValue = "1000") int limit,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);
        CollectionMetaEntity meta = service.get(name, user.tenantId());
        // R1c：导出口径必须与列表一致（数据范围 + 行级策略）
        com.nocobase.auth.AclEnforcer.ScopePlan exportScope =
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId());
        List<Map<String, Object>> records = exportScope.predicate() == null
                ? service.listRecords(name, user.tenantId(), limit)
                : service.listRecords(name, user.tenantId(), limit, null, null,
                        exportScope.predicate().sql(), exportScope.predicate().params());
        records = aclEnforcer.filterInScope(exportScope, records);
        records = rowAclService.filterReadable(
                user.tenantId(), name, records, rowAclPrincipal(user));
        records = records.stream()
                .map(r -> aclEnforcer.filterRecord(user.userId(), user.tenantId(), name, r))
                .toList();
        // 字段顺序:fields_json 中的顺序
        List<String> headers = new java.util.ArrayList<>();
        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fields = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(meta.getFieldsJson(), List.class);
            for (Map<String, Object> f : fields) {
                headers.add((String) f.get("name"));
            }
        } catch (Exception e) {
            // PHASE96 B4a: 此前是空 catch —— fieldsJson 解析失败时 headers 静默为空，
            // 导出的 CSV 只剩一个空表头，用户完全看不出哪里错了。改为记 WARN。
            log.warn("[CSV 导出] 表头解析失败，导出将只有空表头：collection={}, err={}", name, e.getMessage());
        }
        // 中文表头（Excel 友好）+ UTF-8 BOM 防中文乱码 + 公式注入防护
        Map<String, String> labelMap = new java.util.HashMap<>();
        for (FieldDef f : service.parseFields(meta)) labelMap.put(f.name(), f.label() != null ? f.label() : f.name());
        StringBuilder csv = new StringBuilder("\uFEFF");
        List<String> headerLabels = new java.util.ArrayList<>();
        for (String h : headers) headerLabels.add(labelMap.getOrDefault(h, h));
        csv.append(String.join(",", headerLabels.stream().map(h -> escapeCsv(safeCsvCell(h))).toList())).append("\n");
        for (Map<String, Object> r : records) {
            List<String> row = new java.util.ArrayList<>();
            for (String h : headers) {
                Object v = r.get(h);
                row.add(escapeCsv(safeCsvCell(v == null ? "" : v.toString())));
            }
            csv.append(String.join(",", row)).append("\n");
        }
        String filename = name + "_" + java.time.LocalDate.now() + ".csv";
        String encodedFilename = java.net.URLEncoder.encode(labelOrName(meta) + "_" + java.time.LocalDate.now() + ".csv",
                java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
        String filterInfo = "limit=" + limit;
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "collection.export_csv", "collection", name,
                Map.of("collection_name", name, "exported_rows", records.size(),
                        "filter", filterInfo));
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + filename + "\"; filename*=UTF-8''" + encodedFilename)
                .contentType(new org.springframework.http.MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8));
        if (!exportScope.isAll()) builder.header("X-Data-Scope-Filtered", "true");
        return builder.body(csv.toString());
    }

    /**
     * PHASE10: Excel / PDF 导出。
     *
     * <p>取数链路与 {@link #exportCsv} 完全一致（ACL 权限 → 字段级过滤 → 行级过滤 →
     * 解析表头 → 审计），仅最后一步改为把数据交给 Python 渲染成 xlsx / pdf。
     *
     * <p>Python 不可用时降级为 503 + 明确提示（不静默返回空文件）。
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{name}/export-file")
    public ResponseEntity<?> exportFile(
            @PathVariable String name,
            @RequestParam(defaultValue = "xlsx") String format,
            @RequestParam(defaultValue = "1000") int limit,
            @AuthenticationPrincipal com.nocobase.auth.JwtAuthFilter.AuthenticatedUser user
    ) {
        // 1. ACL 权限校验（与 exportCsv 一致）
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);

        // 2. 取 meta + records
        CollectionMetaEntity meta = service.get(name, user.tenantId());
        // R1c：数据范围与列表同源
        com.nocobase.auth.AclEnforcer.ScopePlan exportScope =
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId());
        List<Map<String, Object>> records = exportScope.predicate() == null
                ? service.listRecords(name, user.tenantId(), limit)
                : service.listRecords(name, user.tenantId(), limit, null, null,
                        exportScope.predicate().sql(), exportScope.predicate().params());
        records = aclEnforcer.filterInScope(exportScope, records);

        // 3. 行级表达式可能依赖字段 ACL 隐藏字段，因此先 ROW 过滤再字段裁剪。
        records = rowAclService.filterReadable(
                user.tenantId(), name, records, rowAclPrincipal(user));
        records = records.stream()
                .map(r -> aclEnforcer.filterRecord(user.userId(), user.tenantId(), name, r))
                .toList();

        // 4. 解析表头（fields_json 顺序；失败记 WARN 而非静默）
        List<String> headers = new java.util.ArrayList<>();
        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fields = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(meta.getFieldsJson(), List.class);
            for (Map<String, Object> f : fields) {
                headers.add((String) f.get("name"));
            }
        } catch (Exception e) {
            log.warn("[文件导出] 表头解析失败，导出将只有空表头：collection={}, err={}",
                    name, e.getMessage());
        }

        // 5. 组装二维数据（列顺序严格按 headers）
        List<List<Object>> rows = new java.util.ArrayList<>();
        for (Map<String, Object> r : records) {
            List<Object> row = new java.util.ArrayList<>();
            for (String h : headers) {
                row.add(r.get(h));
            }
            rows.add(row);
        }

        // 6. 调 Python 生成文件；按失败原因区分 code（5003 依赖缺失 / 5004 数据或契约问题）
        String filename = name + "_" + java.time.LocalDate.now()
                + com.nocobase.export.ExportFileService.extensionOf(format);
        com.nocobase.export.ExportFileService.Result result =
                exportFileService.build(format, headers, rows, name);
        if (!result.isSuccess()) {
            com.nocobase.export.ExportFailureReason reason = result.reason();
            log.error("[文件导出] 生成失败 collection={} format={} reason={}",
                    name, format, reason);
            // 5003 = 服务不可用（可选依赖缺失，冒烟可 SKIP）
            // 5004 = 数据或契约问题（表头空 / 格式不支持 / Python 返空，属真实缺陷，冒烟应 FAIL）
            HttpStatus status = reason.getCode() == 5003
                    ? HttpStatus.SERVICE_UNAVAILABLE
                    : HttpStatus.INTERNAL_SERVER_ERROR;
            return ResponseEntity.status(status)
                    .body(Map.of("code", reason.getCode(), "message",
                            reason.getMessage(), "data", Map.of()));
        }
        byte[] data = result.data();

        // 7. 审计（与 exportCsv 一致，额外记录 format）
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "collection.export_file", "collection", name,
                Map.of("collection_name", name, "exported_rows", records.size(),
                        "format", format, "filter", "limit=" + limit));

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE,
                        com.nocobase.export.ExportFileService.mediaTypeOf(format))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"");
        if (!exportScope.isAll()) builder.header("X-Data-Scope-Filtered", "true");
        return builder.body(data);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping(value = "/{name}/import", consumes = "multipart/form-data")
    public Map<String, Object> importCsv(
            @PathVariable String name,
            @org.springframework.web.bind.annotation.RequestPart("file") org.springframework.web.multipart.MultipartFile file,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.CREATE);
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件为空");
        }
        java.util.List<Map<String, Object>> failed = new java.util.ArrayList<>();
        int success = 0;
        int total = 0;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(file.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            String headerLine = br.readLine();
            if (headerLine == null || headerLine.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CSV 表头为空");
            }
            if (headerLine.startsWith("\uFEFF")) headerLine = headerLine.substring(1);
            String[] rawHeaders = parseCsvLine(headerLine);
            // 支持导出文件的中文 label 表头再导入：label -> fieldName
            java.util.Map<String, String> labelToName = new java.util.HashMap<>();
            for (FieldDef fd : fieldsOf(name)) {
                if (fd.label() != null) labelToName.put(fd.label(), fd.name());
            }
            String[] headers = new String[rawHeaders.length];
            for (int i = 0; i < rawHeaders.length; i++) {
                String h = rawHeaders[i].trim();
                headers[i] = labelToName.getOrDefault(h, h);
            }
            // 校验整批导入字段的写权限（一次校验，避免逐行绕过）
            java.util.Set<String> importFields = new java.util.HashSet<>();
            for (String h : headers) importFields.add(h);
            aclEnforcer.assertCanWriteFields(user.userId(), user.tenantId(), name,
                    importFields.stream().collect(java.util.stream.Collectors.toMap(k -> k, k -> "")),
                    com.nocobase.auth.AclPolicyEntity.Action.CREATE);
            String line;
            int rowNum = 1; // 表头是 1
            while ((line = br.readLine()) != null) {
                rowNum++;
                if (line.isBlank()) continue;
                total++;
                try {
                    String[] values = parseCsvLine(line);
                    Map<String, Object> data = new java.util.LinkedHashMap<>();
                    for (int i = 0; i < headers.length && i < values.length; i++) {
                        String v = values[i].trim();
                        if (!v.isEmpty()) data.put(headers[i].trim(), v);
                    }
                    if (data.containsKey("status") && !data.containsKey("id")) {
                        // 保持导入原样字段
                    }
                    UUID insertedId = service.insertRecord(name, data, user.tenantId(), user.userId());
                    success++;
                } catch (Exception e) {
                    failed.add(Map.of("row", rowNum, "error", e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
        } catch (java.io.IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "解析失败: " + e.getMessage());
        }
        auditService.log(user.tenantId(), user.userId().toString(), user.username(),
                "collection.import_csv", "collection", name,
                Map.of("collection_name", name, "total", total, "success", success, "failed", failed.size()));
        return Map.of(
                "code", 0, "message", "imported",
                "data", Map.of(
                        "total", total,
                        "success", success,
                        "failed", failed.size(),
                        "errors", failed
                )
        );
    }

    private static String escapeCsv(String s) {
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    // 简易 CSV 行解析(支持双引号转义)
    private static String[] parseCsvLine(String line) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"'); i++;
                    } else inQuotes = false;
                } else cur.append(c);
            } else {
                if (c == ',') { out.add(cur.toString()); cur.setLength(0); }
                else if (c == '"') inQuotes = true;
                else cur.append(c);
            }
        }
        out.add(cur.toString());
        return out.toArray(new String[0]);
    }

    // ============================================================
    //  DTO
    // ============================================================

    /** US-007: JSON Schema 导入请求。schema 为 JSON 字符串。 */
    public record ImportSchemaRequest(
            @NotBlank
            @Pattern(regexp = "^[a-z][a-z0-9_]{0,63}$", message = "name 必须是小写字母开头")
            String name,
            String title,
            String description,
            @NotBlank
            String schema
    ) {}
    private Map<String, Object> toDto(CollectionMetaEntity meta) {
        Map<String, Object> dto = new java.util.HashMap<>();
        dto.put("id", meta.getId().toString());
        dto.put("name", meta.getName());
        dto.put("title", meta.getTitle() != null ? meta.getTitle() : meta.getName());
        dto.put("description", meta.getDescription() != null ? meta.getDescription() : "");
        dto.put("fields_json", meta.getFieldsJson());
        dto.put("tenant_id", meta.getTenantId());
        dto.put("created_at", meta.getCreatedAt().toString());
        return dto;
    }

    public record CreateCollectionRequest(
            @NotBlank
            @Pattern(regexp = "^[a-z][a-z0-9_]{0,63}$", message = "name 必须是小写字母开头")
            String name,
            String title,
            String description,
            List<FieldDef> fields
    ) {
        public CreateCollectionRequest {
            if (fields == null) fields = List.of();
        }
    }

    public record UpdateCollectionRequest(
            String title,
            String description
    ) {}

    public record RenameFieldRequest(
            @NotBlank
            @Pattern(regexp = "^[a-z][a-z0-9_]{0,63}$")
            String newName
    ) {}

    /**
     * R2-B: 聚合查询接口 — 复用 DynamicTableManager.aggregate。
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{name}/aggregate")
    public Map<String, Object> aggregate(
            @PathVariable String name,
            @RequestBody AggregateRequest request,
            @AuthenticationPrincipal AuthenticatedUser user
    ) {
        aclEnforcer.assertCan(user.userId(), user.tenantId(), name,
                com.nocobase.auth.AclPolicyEntity.Action.READ);
        // R1c：聚合无法后过滤，必须把数据范围谓词下推进 SQL
        com.nocobase.auth.AclEnforcer.ScopePlan scope =
                aclEnforcer.resolveScopePlan(user.userId(), user.tenantId());
        if (scope.customFallback() || rowAclService.hasPolicies(user.tenantId(), name, "read")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "当前策略不支持聚合下推（ROW/CUSTOM），请使用受行级过滤的明细导出");
        }
        List<com.nocobase.meta.DynamicTableManager.AggSpec> aggSpecs =
                request.aggSpecs == null ? List.of() : request.aggSpecs.stream()
                        .map(s -> new com.nocobase.meta.DynamicTableManager.AggSpec(s.field, s.agg, null))
                        .toList();
        List<com.nocobase.meta.CollectionService.FilterRule> aggFilters =
                request.filters == null ? List.of() : request.filters.stream()
                        .map(f -> new com.nocobase.meta.CollectionService.FilterRule(f.field, f.op, f.value))
                        .toList();
        List<Map<String, Object>> result = scope.predicate() == null
                ? service.aggregate(name, request.groupByFields, aggSpecs, aggFilters, user.tenantId())
                : service.aggregate(name, user.tenantId(), request.groupByFields, aggSpecs, aggFilters,
                        scope.predicate().sql(), scope.predicate().params());
        return Map.of("code", 0, "message", "success", "data", result);
    }

    public record BatchInsertRequest(List<Map<String, Object>> data) {}

    public record BatchUpdateRequest(List<com.nocobase.meta.CollectionService.BatchUpdateItem> items) {}

    public record BatchDeleteRequest(List<String> ids) {}

    public record AggregateRequest(
            List<String> groupByFields,
            List<AggSpecItem> aggSpecs,
            List<FilterRuleItem> filters
    ) {}

    public record AggSpecItem(String field, String agg) {}

    public record FilterRuleItem(String field, String op, Object value) {}

    private String labelOrName(CollectionMetaEntity meta) {
        return meta.getTitle() != null && !meta.getTitle().isBlank() ? meta.getTitle() : meta.getName();
    }

    private String safeCsvCell(String v) {
        if (v == null || v.isEmpty()) return "";
        String candidate = v.replaceFirst("^[\\u0000-\\u0020]+", "");
        if (!candidate.isEmpty() && "=+-@".indexOf(candidate.charAt(0)) >= 0) {
            return "'" + v;
        }
        return v;
    }
}
