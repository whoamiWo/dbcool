package com.nocobase.meta;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nocobase.auth.AclPolicyEntity;
import com.nocobase.auth.AclPolicyRepository;
import com.nocobase.auth.RoleRepository;
import com.nocobase.common.ExpressionEvaluator;
import com.nocobase.meta.formula.FormulaEngine;
import com.nocobase.meta.rollup.RollupEngine;
import com.nocobase.tenant.TenantContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Collection 服务 — Week 7 扩展支持 update / addField / removeField。
 *
 * <p>Week 42:读取时计算 formula / rollup / lookup 派生字段。
 */
@Service
public class CollectionService {

    private static final Logger log = LoggerFactory.getLogger(CollectionService.class);

    private final CollectionRepository repository;
    private final DynamicTableManager tableManager;
    private final AsyncMigrationService migrationService;
    private final ObjectMapper objectMapper;
    private final ExpressionEvaluator expressionEvaluator;
    private final RelationResolver relationResolver;
    /** Week 42 D2.2: 自动管理反向关系 (belongsTo → hasMany)。 */
    private final InverseRelationManager inverseManager;
    /** T1: ACL 播种依赖。 */
    private final RoleRepository roleRepository;
    private final AclPolicyRepository aclPolicyRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nocobase.acl.AclRowPolicyRepository rowPolicyRepository;
    /**
     * PHASE125:记录版本留痕服务。
     *
     * <p>注意:兼容既有测试的自建构造器传 {@code null},故所有使用处必须判空 ——
     * 留痕失败/缺失不得影响业务主流程。
     */
    private final RecordVersionService recordVersionService;
    /** Wave 4 C2: 集合元数据版本管理。 */
    private final CollectionVersionRepository versionRepository;

    /** 兼容既有测试：自建无状态依赖实例。 */
    public CollectionService(
            CollectionRepository repository,
            DynamicTableManager tableManager,
            AsyncMigrationService migrationService,
            ObjectMapper objectMapper
    ) {
        this(repository, tableManager, migrationService, objectMapper,
                new ExpressionEvaluator(),
                new RelationResolver(repository, tableManager, objectMapper),
                new InverseRelationManager(repository, objectMapper),
                null, null, null, null);
    }

    @Autowired
    public CollectionService(
            CollectionRepository repository,
            DynamicTableManager tableManager,
            AsyncMigrationService migrationService,
            ObjectMapper objectMapper,
            ExpressionEvaluator expressionEvaluator,
            RelationResolver relationResolver,
            InverseRelationManager inverseManager,
            RoleRepository roleRepository,
            AclPolicyRepository aclPolicyRepository,
            RecordVersionService recordVersionService,
            CollectionVersionRepository versionRepository
    ) {
        this.repository = repository;
        this.tableManager = tableManager;
        this.migrationService = migrationService;
        this.objectMapper = objectMapper;
        this.expressionEvaluator = expressionEvaluator;
        this.relationResolver = relationResolver;
        this.inverseManager = inverseManager;
        this.roleRepository = roleRepository;
        this.aclPolicyRepository = aclPolicyRepository;
        this.recordVersionService = recordVersionService;
        this.versionRepository = versionRepository;
    }

    @Transactional
    @CacheEvict(value = "collectionList", allEntries = true)  // PHASE136: create 后失效全量缓存
    public CollectionMetaEntity create(
            String name, String title, String description,
            List<FieldDef> fields, String tenantId, UUID createdBy
    ) {
        if (repository.existsByName(name)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Collection 已存在: " + name);
        }
        tableManager.createTable(name);
        CollectionMetaEntity meta = new CollectionMetaEntity();
        meta.setId(UUID.randomUUID());
        meta.setName(name);
        meta.setTitle(title);
        meta.setDescription(description);
        try {
            meta.setFieldsJson(objectMapper.writeValueAsString(fields == null ? List.of() : fields));
        } catch (Exception e) {
            throw new RuntimeException("fields 序列化失败", e);
        }
        meta.setTenantId(tenantId);
        meta.setCreatedAt(Instant.now());
        meta.setCreatedBy(createdBy);
        CollectionMetaEntity saved = repository.save(meta);

        // T1: 创建成功后为 admin 角色播种 ACL 策略 (READ/CREATE/UPDATE/DELETE)
        seedAdminAclForCollection(name, tenantId);
        // 普通角色权限必须由管理员显式授予；自动放权会绕过既有 ACL 管理流程。
        return saved;
    }

    /** T1: 为指定集合的 admin 角色播种 ACL 策略 (幂等)。 */
    private void seedAdminAclForCollection(String collectionName, String tenantId) {
        log.info("[ACL] seedAdminAclForCollection called: collection={}, tenant={}, roleRepo={}, aclRepo={}",
                collectionName, tenantId,
                roleRepository != null ? "present" : "null",
                aclPolicyRepository != null ? "present" : "null");
        if (roleRepository == null || aclPolicyRepository == null) {
            // 测试环境或手动构造时可能为 null，跳过播种
            log.warn("[ACL] Skipping seeding: repositories are null");
            return;
        }
        var adminRoleOpt = roleRepository.findByNameAndTenantId("admin", tenantId);
        if (adminRoleOpt.isEmpty()) {
            log.warn("[ACL] admin role not found for tenant={}", tenantId);
            return;
        }
        UUID adminRoleId = adminRoleOpt.get().getId();
        AclPolicyEntity.Action[] actions = {
                AclPolicyEntity.Action.READ,
                AclPolicyEntity.Action.CREATE,
                AclPolicyEntity.Action.UPDATE,
                AclPolicyEntity.Action.DELETE
        };

        for (AclPolicyEntity.Action action : actions) {
            var existing = aclPolicyRepository.findByRoleIdAndTenantId(adminRoleId, tenantId).stream()
                    .filter(p -> p.getType() == AclPolicyEntity.Type.ACTION
                            && collectionName.equals(p.getSubject())
                            && p.getAction() == action)
                    .findFirst();
            if (existing.isPresent()) {
                continue; // 已存在，跳过
            }
            AclPolicyEntity policy = new AclPolicyEntity();
            policy.setId(UUID.randomUUID());
            policy.setRoleId(adminRoleId);
            policy.setType(AclPolicyEntity.Type.ACTION);
            policy.setSubject(collectionName);
            policy.setAction(action);
            policy.setConfigJson("{}");
            policy.setTenantId(tenantId);
            policy.setCreatedAt(Instant.now());
            aclPolicyRepository.save(policy);
            log.info("[ACL] Seeded {} policy for collection={}, role=admin, tenant={}",
                    action, collectionName, tenantId);
        }
    }

    /**
     * 列出租户下所有 collection。
     *
     * <p><b>PHASE136 性能修复：</b>加入 Caffeine 本地缓存（TTL 5s，最大 200 租户）。
     * 压测实证：50 VU 下 http 线程栈全部阻塞在
     * {@code org.postgresql.core.v3.QueryExecutorImpl.processResults}（等 PG 响应），
     * 单请求串行仅 5.5ms，但 50 并发时 P95 达 462ms —— 典型 DB 往返放大。
     * 该端点是元数据读取（低频变更、高频读取），适合短 TTL 缓存。
     * 写入路径（create/update/addField/removeField）通过 {@code @CacheEvict} 主动失效。
     *
     * <p>返回列表为不可变副本，避免调用方意外修改缓存内容。
     */
    @Cacheable(value = "collectionList", key = "#tenantId")
    public List<CollectionMetaEntity> list(String tenantId) {
        return List.copyOf(repository.findByTenantId(tenantId));
    }

    public CollectionMetaEntity get(String name, String tenantId) {
        return repository.findByNameAndTenantId(name, tenantId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Collection 不存在或无权访问：" + name));
    }

    /** 内部方法：使用 TenantContext 获取（仅限内部调用）。 */
    public CollectionMetaEntity get(String name) {
        return get(name, TenantContext.currentTenantId());
    }

    /** Wave 4 C2: 保存字段变更版本。 */
    private void saveVersion(CollectionMetaEntity meta, UUID userId, String changeDesc) {
        if (versionRepository == null || meta.getId() == null) {
            return;
        }
        try {
            Integer maxVer = versionRepository.findMaxVersionByCollectionId(meta.getId());
            Integer nextVersion = (maxVer != null ? maxVer : 0) + 1;
            CollectionVersionEntity ver = new CollectionVersionEntity();
            ver.setCollectionId(meta.getId());
            ver.setVersion(nextVersion);
            ver.setFieldsJson(meta.getFieldsJson());
            ver.setChangeDesc(changeDesc);
            ver.setTenantId(meta.getTenantId());
            ver.setCreatedAt(Instant.now());
            ver.setCreatedBy(userId);
            versionRepository.save(ver);
        } catch (Exception e) {
            log.warn("保存版本失败 collectionId={} desc={}", meta.getId(), changeDesc, e);
        }
    }

    // ============================================================
    //  Wave 4 C2: 集合元数据版本管理 — 查询 / 对比 / 回滚
    // ============================================================

    /**
     * 列出指定 collection 的所有版本 (摘要，不含字段详情)。
     *
     * @param name collection 名称
     * @param tenantId 租户 ID
     * @return 版本摘要列表,按版本号降序
     */
    public List<Map<String, Object>> listVersions(String name, String tenantId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问");
        }
        if (versionRepository == null) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (CollectionVersionEntity v : versionRepository.findByCollectionIdOrderByVersionDesc(meta.getId())) {
            Map<String, Object> m = new java.util.HashMap<>();
            m.put("version", v.getVersion());
            m.put("changeDesc", v.getChangeDesc());
            m.put("createdAt", v.getCreatedAt() == null ? null : v.getCreatedAt().toString());
            m.put("createdBy", v.getCreatedBy());
            result.add(m);
        }
        return result;
    }

    /**
     * 获取指定版本的完整字段定义。
     */
    public List<FieldDef> getVersionFields(String name, int version, String tenantId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问");
        }
        if (versionRepository == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在");
        }
        CollectionVersionEntity v = versionRepository.findByCollectionIdAndVersion(meta.getId(), version);
        if (v == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在: " + version);
        }
        try {
            return objectMapper.readValue(v.getFieldsJson(), new TypeReference<List<FieldDef>>() {});
        } catch (Exception e) {
            throw new RuntimeException("版本 fields 解析失败", e);
        }
    }

    /**
     * 对比两个版本的字段差异。
     *
     * @return 差异列表:[{op: "added"|"removed"|"changed", field, detail}]
     */
    public List<Map<String, Object>> diffVersions(String name, int fromVersion, int toVersion, String tenantId) {
        List<FieldDef> from = getVersionFields(name, fromVersion, tenantId);
        List<FieldDef> to = getVersionFields(name, toVersion, tenantId);
        Map<String, FieldDef> fromMap = new java.util.HashMap<>();
        from.forEach(f -> fromMap.put(f.name(), f));
        Map<String, FieldDef> toMap = new java.util.HashMap<>();
        to.forEach(f -> toMap.put(f.name(), f));

        List<Map<String, Object>> diffs = new ArrayList<>();
        for (FieldDef f : to) {
            if (!fromMap.containsKey(f.name())) {
                diffs.add(Map.of("op", "added", "field", f.name(), "detail", f.type()));
            } else if (!fromMap.get(f.name()).equals(f)) {
                diffs.add(Map.of("op", "changed", "field", f.name(), "detail", fromMap.get(f.name()).type() + " -> " + f.type()));
            }
        }
        for (FieldDef f : from) {
            if (!toMap.containsKey(f.name())) {
                diffs.add(Map.of("op", "removed", "field", f.name(), "detail", f.type()));
            }
        }
        return diffs;
    }

    /**
     * 回滚到指定版本 — 将历史版本的字段定义写回 collection（同时生成新版本记录）。
     *
     * @return 回滚后的 meta
     */
    @Transactional
    @CacheEvict(value = "collectionList", allEntries = true)
    public CollectionMetaEntity rollbackToVersion(String name, int version, String tenantId, UUID userId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作");
        }
        List<FieldDef> target = getVersionFields(name, version, tenantId);
        try {
            meta.setFieldsJson(objectMapper.writeValueAsString(target));
        } catch (Exception e) {
            throw new RuntimeException("fields 序列化失败", e);
        }
        repository.save(meta);
        saveVersion(meta, userId, "rollbackTo: v" + version);
        return meta;
    }

    public List<FieldDef> parseFields(CollectionMetaEntity meta) {
        try {
            return objectMapper.readValue(meta.getFieldsJson(), new TypeReference<List<FieldDef>>() {});
        } catch (Exception e) {
            throw new RuntimeException("fields 解析失败", e);
        }
    }

    @Transactional
    @CacheEvict(value = "collectionList", allEntries = true)  // PHASE136
    public CollectionMetaEntity updateMeta(String name, String title, String description, String tenantId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改");
        }
        if (title != null) meta.setTitle(title);
        if (description != null) meta.setDescription(description);
        return repository.save(meta);
    }

    /**
     * 添加字段.同步执行,失败转异步.
     *
     * @return null = 同步成功;UUID = 异步 job_id
     */
    @Transactional
    @CacheEvict(value = "collectionList", allEntries = true)  // PHASE136
    public UUID addField(String name, FieldDef field, String tenantId, UUID userId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改");
        }
        List<FieldDef> fields = new ArrayList<>(parseFields(meta));
        if (fields.stream().anyMatch(f -> f.name().equals(field.name()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "字段已存在: " + field.name());
        }
        fields.add(field);
        try {
            meta.setFieldsJson(objectMapper.writeValueAsString(fields));
        } catch (Exception e) {
            throw new RuntimeException("fields 序列化失败", e);
        }
        repository.save(meta);
        // Wave 4 C2: 记录字段变更版本
        saveVersion(meta, userId, "addField: " + field.name());
        // Week 42 D2.2: 自动反向关系 — belongsTo 在 target collection 加 hasMany
        inverseManager.handleAddedField(meta, field);
        try {
            migrationService.executeSync(name, MigrationJobEntity.Operation.ADD_FIELD,
                    Map.of("name", field.name(), "type", field.type()));
            return null;
        } catch (AsyncMigrationService.LockTimeoutException e) {
            return migrationService.submitAsync(name, tenantId,
                    MigrationJobEntity.Operation.ADD_FIELD,
                    Map.of("name", field.name(), "type", field.type()), userId);
        }
    }

    @Transactional
    @CacheEvict(value = "collectionList", allEntries = true)  // PHASE136
    public UUID removeField(String name, String fieldName, String tenantId, UUID userId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改");
        }
        List<FieldDef> fields = new ArrayList<>(parseFields(meta));
        boolean removed = fields.removeIf(f -> f.name().equals(fieldName));
        if (!removed) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "字段不存在: " + fieldName);
        }
        try {
            meta.setFieldsJson(objectMapper.writeValueAsString(fields));
        } catch (Exception e) {
            throw new RuntimeException("fields 序列化失败", e);
        }
        repository.save(meta);
        // Wave 4 C2: 记录字段变更版本
        saveVersion(meta, userId, "removeField: " + fieldName);
        // Week 42 D2.2: 清理反向关系 — 删源 belongsTo 时一并清理 target 的 hasMany
        inverseManager.handleRemovedField(meta, fieldName);
        try {
            migrationService.executeSync(name, MigrationJobEntity.Operation.DROP_FIELD,
                    Map.of("name", fieldName));
            return null;
        } catch (AsyncMigrationService.LockTimeoutException e) {
            return migrationService.submitAsync(name, tenantId,
                    MigrationJobEntity.Operation.DROP_FIELD,
                    Map.of("name", fieldName), userId);
        }
    }

    @Transactional
    @CacheEvict(value = "collectionList", allEntries = true)  // PHASE136
    public UUID renameField(String name, String oldName, String newName, String tenantId, UUID userId) {
        CollectionMetaEntity meta = get(name);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改");
        }
        if (oldName.equals(newName)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新旧名称相同");
        }
        List<FieldDef> fields = new ArrayList<>(parseFields(meta));

        // 先检查 newName 是不是已经在 list 里(说明原来就有同名,不是从 oldName 改的)
        long existingCount = fields.stream().filter(f -> f.name().equals(newName)).count();
        boolean hasOldName = fields.stream().anyMatch(f -> f.name().equals(oldName));
        if (!hasOldName) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "字段不存在: " + oldName);
        }
        if (existingCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目标字段名已存在: " + newName);
        }

        // 替换 oldName → newName
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).name().equals(oldName)) {
                FieldDef old = fields.get(i);
                fields.set(i, new FieldDef(newName, old.type(), old.required(), old.label(), old.options(), old.primaryKey(), old.unique(), old.defaultValue(), old.comment()));
                break;
            }
        }
        try {
            meta.setFieldsJson(objectMapper.writeValueAsString(fields));
        } catch (Exception e) {
            throw new RuntimeException("fields 序列化失败", e);
        }
        repository.save(meta);
        // Wave 4 C2: 记录字段变更版本
        saveVersion(meta, userId, "renameField: " + oldName + " -> " + newName);
        try {
            migrationService.executeSync(name, MigrationJobEntity.Operation.RENAME_FIELD,
                    Map.of("oldName", oldName, "newName", newName));
            return null;
        } catch (AsyncMigrationService.LockTimeoutException e) {
            return migrationService.submitAsync(name, tenantId,
                    MigrationJobEntity.Operation.RENAME_FIELD,
                    Map.of("oldName", oldName, "newName", newName), userId);
        }
    }

    // ============================================================
    //  Records(Week 5)
    // ============================================================

    public UUID insertRecord(String collectionName, Map<String, Object> data, String tenantId) {
        return insertRecord(collectionName, data, tenantId, null);
    }

    /**
     * R0：插入记录并写入归属人（created_by）。
     *
     * <p>客户端提交的 {@code created_by/createdBy} 一律剥离 —— 归属只能由服务端
     * 根据当前操作者写入，防止伪造。
     */
    public UUID insertRecord(String collectionName, Map<String, Object> data, String tenantId,
                             UUID actorId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        Map<String, Object> safeData = stripSystemKeys(data);
        // US-003:字段约束(默认值填充 + 必填/唯一/主键校验)
        Map<String, Object> effective = applyFieldConstraints(meta, safeData, null, true);
        UUID id = UUID.randomUUID();
        try {
            String json = objectMapper.writeValueAsString(effective);
            if (actorId == null) {
                tableManager.insertRecord(collectionName, id.toString(), json);
            } else {
                tableManager.insertRecord(collectionName, id.toString(), json, actorId);
            }
            return id;
        } catch (Exception e) {
            throw new RuntimeException("record 序列化失败", e);
        }
    }

    /**
     * Round 3：剥离系统保留键（snake_case 与 camelCase 两种写法）。
     *
     * <p>系统列由数据库维护，绝不能来自客户端：
     * <ul>
     *   <li>{@code id} —— 主键，由服务端生成</li>
     *   <li>{@code created_by/created_at} —— 归属与创建时间</li>
     *   <li>{@code updated_by/updated_at} —— 最后修改人与时间</li>
     *   <li>{@code deleted_by/deleted_at} —— 软删除信息</li>
     * </ul>
     *
     * <p>插入/更新都会经过这里。读取投影（{@code RECORD_PROJECTION}）会把系统列合并进
     * 返回 JSON，更新时的读-改-写流程若不剥离，会把系统列回写进 {@code extra} 并允许
     * 客户端伪造 {@code updated_by}。collection 若声明同名字段，以系统列为准。
     */
    private static Map<String, Object> stripSystemKeys(Map<String, Object> data) {
        if (data == null || data.isEmpty()) return data;
        boolean hasSystemKey = false;
        for (String key : data.keySet()) {
            if (SYSTEM_KEYS.contains(key)) {
                hasSystemKey = true;
                break;
            }
        }
        if (!hasSystemKey) return data;
        Map<String, Object> copy = new java.util.HashMap<>(data);
        copy.keySet().removeAll(SYSTEM_KEYS);
        return copy;
    }

    /** 系统保留键；与 {@code DynamicTableManager} 的系统列一一对应。 */
    private static final java.util.Set<String> SYSTEM_KEYS = java.util.Set.of(
            "id",
            "created_by", "createdBy", "created_at", "createdAt",
            "updated_by", "updatedBy", "updated_at", "updatedAt",
            "deleted_by", "deletedBy", "deleted_at", "deletedAt");

    /**
     * US-003:应用字段约束 —— 默认值填充、必填校验、唯一校验、主键(=必填+唯一)。
     *
     * <p>语义说明:
     * <ul>
     *   <li><b>defaultValue</b>:字段缺失或为空时自动填充</li>
     *   <li><b>required / primaryKey</b>:填充后仍为空 → 400</li>
     *   <li><b>unique / primaryKey</b>:值非 null 且库中已存在同值 → 409(遵循 SQL NULL 语义,null 不参与唯一性判定)</li>
     * </ul>
     *
     * @param excludeId 非空时排除该记录(更新场景,避免与自身冲突)
     * @return 应用默认值后的有效数据(新 Map,不改动入参)
     */
    Map<String, Object> applyFieldConstraints(CollectionMetaEntity meta,
                                              Map<String, Object> data,
                                              String excludeId) {
        return applyFieldConstraints(meta, data, excludeId, true);
    }

    /**
     * US-003:应用字段约束 — 默认值填充、必填校验、唯一校验、主键 (=必填 + 唯一)、格式校验、自动字段维护。
     */
    Map<String, Object> applyFieldConstraints(CollectionMetaEntity meta,
                                              Map<String, Object> data,
                                              String excludeId,
                                              boolean isInsert) {
        return applyFieldConstraints(meta, data, excludeId, isInsert, null);
    }

    /**
     * @param userProvided 用户**实际提交**的字段名集合（更新场景用于区分
     *                     "用户手工写入"与"从现有记录 merge 过来的旧值"）。
     *                     为 null 时表示不做区分（兼容既有调用）。
     *
     *                     <p>PHASE71: 缺这个参数时，updateRecord 把 existing merge 进
     *                     data 后调用本方法，自动字段带着旧值被判定为"手工写入" →
     *                     **任何含 createdTime/createdBy 的记录都无法更新（400）**。
     */
    Map<String, Object> applyFieldConstraints(CollectionMetaEntity meta,
                                              Map<String, Object> data,
                                              String excludeId,
                                              boolean isInsert,
                                              java.util.Set<String> userProvided) {
        List<FieldDef> fields = parseFields(meta);
        Map<String, Object> out = new java.util.HashMap<>(data == null ? Map.of() : data);
        java.time.Instant now = java.time.Instant.now();

        for (FieldDef f : fields) {
            if (f == null) continue;
            Object v = out.get(f.name());
            boolean blank = (v == null) || (v instanceof String s && s.isBlank());

            // R1-B: 自动字段保护 — createdTime/createdBy/lastModifiedTime/lastModifiedBy/autonumber 拒绝手工写入
            if (isAutoFieldType(f.type())) {
                boolean providedByUser = userProvided == null || userProvided.contains(f.name());
                if (!blank && !isInsert && providedByUser) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "字段不允许手工写入：" + f.name());
                }
            }

            // R1-B: 自动字段填充
            if ("createdTime".equals(f.type()) && isInsert && blank) {
                out.put(f.name(), java.sql.Timestamp.from(now));
                v = out.get(f.name());
                blank = false;
            } else if ("createdBy".equals(f.type()) && isInsert && blank) {
                // PHASE71: 原先硬编码 "system"，审计追踪完全失效 —— 改为真实用户
                out.put(f.name(), currentUserIdOrSystem());
                v = out.get(f.name());
                blank = false;
            } else if ("lastModifiedTime".equals(f.type())) {
                // PHASE71: 去掉 `&& blank` —— 否则更新时旧值非空就永不刷新
                out.put(f.name(), java.sql.Timestamp.from(now));
                v = out.get(f.name());
                blank = false;
            } else if ("lastModifiedBy".equals(f.type())) {
                // 同上：每次写入都要刷新为本次操作者
                out.put(f.name(), currentUserIdOrSystem());
                v = out.get(f.name());
                blank = false;
            } else if ("autonumber".equals(f.type()) && isInsert && blank) {
                // R1-B: autonumber 并发安全 — 使用数据库序列
                Long seq = tableManager.getNextAutonumber(meta.getName(), f.name());
                out.put(f.name(), seq);
                v = seq;
                blank = false;
            }

            // 1) 默认值填充
            if (blank && f.defaultValue() != null && !f.defaultValue().isBlank()) {
                out.put(f.name(), f.defaultValue());
                v = f.defaultValue();
                blank = false;
            }

            // 2) 必填 / 主键非空
            if ((f.required() || f.primaryKey()) && blank) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "字段必填：" + f.name());
            }

            // R1-B: 格式校验 — email/url/phone
            if (!blank && v instanceof String str) {
                if ("email".equals(f.type()) && !isValidEmail(str)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "邮箱格式无效：" + f.name());
                } else if ("url".equals(f.type()) && !isValidUrl(str)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "URL 格式无效：" + f.name());
                } else if ("phone".equals(f.type()) && !isValidPhone(str)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机号格式无效：" + f.name());
                }
            }

            // 3) 唯一 / 主键唯一性 (null 不参与)
            if ((f.unique() || f.primaryKey()) && !blank) {
                if (tableManager.existsByFieldValue(meta.getName(), f.name(), String.valueOf(v), excludeId)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "字段值已存在 (唯一约束): " + f.name());
                }
            }
        }
        return out;
    }

    private boolean isValidEmail(String email) {
        return email != null && email.matches("^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$");
    }

    /**
     * 当前操作者 id —— 供 createdBy / lastModifiedBy 自动字段使用。
     *
     * <p>PHASE71: 这两个字段此前硬编码为 {@code "system"}，导致审计追踪完全失效
     * （看不出是谁创建/改的）。这里从 SecurityContext 取真实用户；
     * 非 web 上下文（单测、定时任务、API Key 之外的内部调用）回退 {@code "system"}。
     */
    private String currentUserIdOrSystem() {
        try {
            var ctx = org.springframework.security.core.context.SecurityContextHolder.getContext();
            var auth = ctx == null ? null : ctx.getAuthentication();
            if (auth == null || !auth.isAuthenticated()) return "system";
            Object p = auth.getPrincipal();
            if (p instanceof com.nocobase.auth.JwtAuthFilter.AuthenticatedUser u && u.userId() != null) {
                return u.userId().toString();
            }
            String name = auth.getName();
            if (name == null || name.isBlank() || "anonymousUser".equals(name)) return "system";
            return name;
        } catch (Exception e) {
            return "system";
        }
    }

    private boolean isAutoFieldType(String type) {
        return switch (type) {
            case "createdTime", "lastModifiedTime", "createdBy", "lastModifiedBy", "autonumber" -> true;
            default -> false;
        };
    }

    private boolean isValidUrl(String url) {
        return url != null && url.matches("^https?://[\\w.-]+(?:/[\\w./%-]*)?$");
    }

    private boolean isValidPhone(String phone) {
        return phone != null && phone.matches("^\\+?[0-9]{7,20}$");
    }

    public List<Map<String, Object>> listRecords(String collectionName, String tenantId, int limit) {
        return listRecords(collectionName, tenantId, limit, null, null);
    }

    /**
     * 列出记录(Week 17: 服务端 filter + sort).
     *
     * @param sortExpr `"name,-salary"` 逗号分隔字段,`-` 前缀 DESC(白名单由 CollectionField 决定)
     * @param filters  过滤规则镜像前端 FilterRule:[{field, op, value}](Java 端镜像前端 applyFilters 逻辑)
     */
    public List<Map<String, Object>> listRecords(String collectionName, String tenantId,
                                                int limit, String sortExpr,
                                                List<FilterRule> filters) {
        return listRecords(collectionName, tenantId, limit, sortExpr, filters, null, java.util.List.of());
    }

    /**
     * T1.3：带数据范围谓词的列表查询（谓词直接进 SQL WHERE，不再先分页后过滤）。
     */
    public List<Map<String, Object>> listRecords(String collectionName, String tenantId,
                                                int limit, String sortExpr,
                                                List<FilterRule> filters,
                                                String dataScopeWhere,
                                                java.util.List<Object> dataScopeParams) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        List<FieldDef> fields = parseFields(meta);
        List<String> jsonRecords = tableManager.listRecords(
                collectionName, limit, sortExpr, fields, dataScopeWhere, dataScopeParams);
        List<Map<String, Object>> records = jsonRecords.stream()
                .map(json -> {
                    try {
                        Map<String, Object> wrapper = objectMapper.readValue(
                                json,
                                new TypeReference<Map<String, Object>>() {});
                        Object inner = wrapper.get("data");
                        if (inner instanceof Map<?, ?> m) {
                            return (Map<String, Object>) m;
                        }
                        return wrapper;
                    } catch (Exception e) {
                        return Map.<String, Object>of("_raw", json);
                    }
                })
                .toList();
        // Java 端 filter(Week 17):与前端 applyFilters 镜像
        if (filters != null && !filters.isEmpty()) {
            records = records.stream()
                    .filter(r -> filters.stream().allMatch(f -> matchFilter(r.get(f.field), f)))
                    .toList();
        }
        // Week 41 复核 D1.3:formula 求值;D2:关联字段展开(此前显示裸 UUID)
        // Week 42:rollup/lookup 派生字段求值
        records.forEach(r -> {
            applyFormulas(fields, r);
            applyRollupAndLookup(fields, r, tenantId);
            relationResolver.expandRelations(fields, r, tenantId);
        });
        return records;
    }

    /**
     * R3：keyset 分页遍历（搜索索引全量重建用）。
     *
     * @param afterId 上一页最后一条 id；null 表示第一页
     * @return 记录（含 id/created_by 等系统列），按 id 升序
     */
    public List<Map<String, Object>> listRecordsAfter(String collectionName, String tenantId,
                                                       String afterId, int limit) {
        return listRecordsAfter(collectionName, tenantId, afterId, limit, null, java.util.List.of());
    }

    /** 与列表相同的数据范围下推，按 id 游标遍历（供搜索索引重建使用）。 */
    public List<Map<String, Object>> listRecordsAfter(String collectionName, String tenantId,
                                                       String afterId, int limit,
                                                       String dataScopeWhere, java.util.List<Object> dataScopeParams) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        return tableManager.listRecordsAfter(collectionName, afterId, limit, dataScopeWhere, dataScopeParams).stream()
                .map(this::unwrapRecord)
                .toList();
    }

    /** 业务列表游标扫描：按 created_at DESC, id ASC 稳定推进，返回派生字段与关联展开后的记录。 */
    public List<Map<String, Object>> listRecordsPageAfter(String collectionName, String tenantId,
                                                           String cursor, int limit,
                                                           String dataScopeWhere, java.util.List<Object> dataScopeParams) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        List<FieldDef> fields = parseFields(meta);
        List<Map<String, Object>> records = tableManager.listRecordsByCreatedCursor(
                        collectionName, cursor, limit, dataScopeWhere, dataScopeParams).stream()
                .map(this::unwrapRecord)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        records.forEach(r -> {
            applyFormulas(fields, r);
            applyRollupAndLookup(fields, r, tenantId);
            relationResolver.expandRelations(fields, r, tenantId);
        });
        return records;
    }

    /** R4：批量按 id 取记录（搜索 ACL 判定，避免逐条回表）。 */
    public List<Map<String, Object>> getRecordsByIds(String collectionName,
                                                      java.util.Collection<String> ids,
                                                      String tenantId) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        return tableManager.getRecordsByIds(collectionName, ids).stream()
                .map(this::unwrapRecord)
                .toList();
    }

    /** 回收站/版本操作：取单条（含已软删记录，带 created_by/deleted_by）。 */
    public Map<String, Object> getRecordIncludingDeleted(String collectionName, String id,
                                                          String tenantId) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        String json = tableManager.getRecordIncludeDeleted(collectionName, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在"));
        return unwrapRecord(json);
    }

    /** Week 17: 与前端 FilterRule op 完全镜像 */
    boolean matchFilter(Object value, FilterRule rule) {
        if (rule == null || rule.op == null) return true;
        return switch (rule.op) {
            case "eq"       -> value != null && String.valueOf(value).equals(String.valueOf(rule.value));
            case "neq"      -> value != null && !String.valueOf(value).equals(String.valueOf(rule.value));
            case "contains" -> value != null && String.valueOf(value).contains(String.valueOf(rule.value == null ? "" : rule.value));
            case "gt"       -> toDouble(value) > toDouble(rule.value);
            case "lt"       -> toDouble(value) < toDouble(rule.value);
            case "empty"    -> value == null || String.valueOf(value).isEmpty();
            case "notEmpty" -> value != null && !String.valueOf(value).isEmpty();
            default         -> true; // 未知 op 视为通过
        };
    }

    static double toDouble(Object v) {
        if (v == null) return Double.NaN;
        if (v instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return Double.NaN; }
    }

    /**
     * Week 17: 过滤规则 record(与前端 FilterRule 镜像).
     */
    public record FilterRule(String field, String op, Object value) {}

    /**
     * Week 44:BI 聚合通道 — SQL 下推 GROUP BY(供 BiReportService 透视/图表)。
     *
     * <p>聚合由 PostgreSQL 在 {@code data_<collection>} 物理表上完成,
     * 而非把全量记录拉到 Java 内存里归并 —— 后者万级记录即明显延迟且无法利用 GIN 索引。
     * 先做租户归属校验(与 listRecords 一致),再委托 DynamicTableManager 执行下推。
     */
    public List<Map<String, Object>> aggregate(String collectionName, String tenantId,
                                               List<String> groupByFields,
                                               List<DynamicTableManager.AggSpec> aggSpecs,
                                               List<FilterRule> filters) {
        return aggregate(collectionName, tenantId, groupByFields, aggSpecs, filters, null, null);
    }

    /** R1c：带数据范围谓词下推的聚合（参数顺序：filters 在前、scope 在后）。 */
    public List<Map<String, Object>> aggregate(String collectionName, String tenantId,
                                               List<String> groupByFields,
                                               List<DynamicTableManager.AggSpec> aggSpecs,
                                               List<FilterRule> filters,
                                               String dataScopeWhere,
                                               java.util.List<Object> dataScopeParams) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        return tableManager.aggregate(collectionName, groupByFields, aggSpecs, filters,
                dataScopeWhere, dataScopeParams);
    }

    /**
     * Week 41 复核 D1.3:对 formula 字段求值。
     *
     * <p>{@code formula} 此前只有类型名、物理列映射为 TEXT —— 存进去是纯文本,
     * 不会有任何计算行为。这里在读取时按 {@code options.expression} 求值,
     * 变量环境为当前记录本身,因此表达式可直接引用同记录的其他字段
     * (如 {@code price * qty})。
     *
     * <p>求值失败时该字段置 {@code null},不阻断整条记录返回。
     */
    private void applyFormulas(List<FieldDef> fields, Map<String, Object> record) {
        if (fields == null || fields.isEmpty() || record == null || record.isEmpty()) return;
        for (FieldDef f : fields) {
            if (f == null || !"formula".equals(f.type()) || f.options() == null) continue;
            Object expr = f.options().get("expression");
            if (!(expr instanceof String s) || s.isBlank()) continue;
            try {
                // Phase 48:formula 字段改走 FormulaEngine(Airtable 方言,
                // 支持 {field} 引用与 IF/CONCAT/LEFT/... 函数,委托 Aviator 求值)
                record.put(f.name(), FormulaEngine.evaluate(s, record));
            } catch (UnsupportedOperationException e) {
                // 不可变 Map(如解析失败时的 _raw 包装),跳过
                return;
            }
        }
    }

    private void applyRollupAndLookup(List<FieldDef> fields, Map<String, Object> record, String tenantId) {
        if (fields == null || fields.isEmpty() || record == null || record.isEmpty()) return;
        for (FieldDef f : fields) {
            if (f == null || f.options() == null) continue;
            if ("rollup".equals(f.type())) {
                try {
                    String relationField = String.valueOf(f.options().get("relationField"));
                    String targetField = String.valueOf(f.options().get("targetField"));
                    String agg = String.valueOf(f.options().getOrDefault("agg", "SUM"));
                    Object relatedRaw = record.get(relationField);
                    if (relatedRaw == null) continue;
                    List<Map<String, Object>> related =
                            resolveRelatedRecords(resolveTargetCollection(fields, relationField), relatedRaw, tenantId);
                    if (related.isEmpty()) continue;
                    record.put(f.name(), RollupEngine.aggregate(related, agg, targetField));
                } catch (Exception e) {
                    log.warn("[rollup] 字段 {} 求值失败: {}", f.name(), e.getMessage());
                }
            } else if ("lookup".equals(f.type())) {
                try {
                    String relationField = String.valueOf(f.options().get("relationField"));
                    String targetField = String.valueOf(f.options().get("targetField"));
                    Object relatedRaw = record.get(relationField);
                    if (relatedRaw == null) continue;
                    List<Map<String, Object>> related =
                            resolveRelatedRecords(resolveTargetCollection(fields, relationField), relatedRaw, tenantId);
                    if (related.isEmpty()) continue;
                    record.put(f.name(), RollupEngine.lookup(related, targetField));
                } catch (Exception e) {
                    log.warn("[lookup] 字段 {} 求值失败: {}", f.name(), e.getMessage());
                }
            }
        }
    }

    /**
     * 解析关联记录 —— **必须返回完整字段**，否则 rollup / lookup 只能看到 id 与 title。
     *
     * <p>历史缺陷（PHASE71 审计发现）：本方法此前只把关联记录裁剪成
     * {@code {id, title}} 两项，导致：
     * <ul>
     *   <li>{@code rollup} 的 SUM / AVG / MIN / MAX 恒为 0（{@code RollupEngine.sum}
     *       取不到 Number 就跳过）</li>
     *   <li>{@code lookup} 取非 title 字段恒为 null</li>
     *   <li>只有 COUNT 可用（不依赖字段值）</li>
     * </ul>
     * 该缺陷长期未被发现，是因为前端此前无法创建 rollup/lookup 字段
     * （PHASE71 才把它们暴露出来）。
     *
     * <p>修复：先从关联字段的 options 定位目标集合（{@code _inverseSource} 或
     * {@code targetCollection}），再按 id 从物理表加载完整记录。
     * 这里刻意使用 {@code tableManager.getRecord} 而非本类的 {@code getRecord} ——
     * 后者会再次触发 {@code applyRollupAndLookup}，自引用关系下有递归风险。
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> resolveRelatedRecords(String targetCollection, Object relatedRaw, String tenantId) {
        // 1) 收集关联 id（hasMany 存 ID 数组；belongsTo 存单个对象/ID）
        List<String> ids = new ArrayList<>();
        if (relatedRaw instanceof Map<?, ?> map) {
            String id = String.valueOf(map.get("id"));
            if (id != null && !id.isBlank() && !"null".equals(id)) ids.add(id);
        } else if (relatedRaw instanceof Collection<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    String id = String.valueOf(m.get("id"));
                    if (id != null && !id.isBlank() && !"null".equals(id)) ids.add(id);
                } else if (o != null) {
                    ids.add(String.valueOf(o));
                }
            }
        }
        if (ids.isEmpty()) return List.of();

        // 2) 定位不到目标集合 → 退化为 id/title（保持旧行为，至少 COUNT 可用）
        if (targetCollection == null || targetCollection.isBlank()) {
            List<Map<String, Object>> fallback = new ArrayList<>();
            for (String id : ids) {
                Map<String, Object> m = new java.util.HashMap<>();
                m.put("id", id);
                m.put("title", id);
                fallback.add(m);
            }
            return fallback;
        }

        // 3) 按 id 加载完整记录
        List<Map<String, Object>> result = new ArrayList<>();
        for (String id : ids) {
            try {
                String json = tableManager.getRecord(targetCollection, id).orElse(null);
                if (json == null) {
                    result.add(Map.of("id", id));
                    continue;
                }
                Map<String, Object> wrapper = objectMapper.readValue(json, new TypeReference<>() {});
                Object inner = wrapper.get("data");
                Map<String, Object> rec = (inner instanceof Map<?, ?> m)
                        ? (Map<String, Object>) m
                        : wrapper;
                if (rec.get("id") == null) rec.put("id", id);
                result.add(rec);
            } catch (Exception e) {
                log.warn("[relation] 加载关联记录失败 collection={} id={}: {}",
                        targetCollection, id, e.getMessage());
                result.add(Map.of("id", id));
            }
        }
        return result;
    }

    /**
     * 从字段定义里解析关联字段指向的目标集合名。
     *
     * <p>两种来源：
     * <ul>
     *   <li>{@code _inverseSource} —— belongsTo 自动生成的反向 hasMany
     *       （见 {@link InverseRelationManager#KEY_INVERSE_SOURCE}）</li>
     *   <li>{@code targetCollection} —— 手工定义 hasMany 时显式指定</li>
     * </ul>
     */
    private String resolveTargetCollection(List<FieldDef> fields, String relationField) {
        if (fields == null || relationField == null) return null;
        for (FieldDef f : fields) {
            if (f == null || !relationField.equals(f.name()) || f.options() == null) continue;
            Object src = f.options().get(InverseRelationManager.KEY_INVERSE_SOURCE);
            if (src != null && !String.valueOf(src).isBlank()) return String.valueOf(src);
            Object tc = f.options().get("targetCollection");
            if (tc != null && !String.valueOf(tc).isBlank()) return String.valueOf(tc);
        }
        return null;
    }

    // ============================================================
    //  Week 14.5 P3-3 补完:单条 get / update / delete
    // ============================================================

    public Map<String, Object> getRecord(String collectionName, String id, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒否访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        String json = tableManager.getRecord(collectionName, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在"));
        try {
            // DB 里存的是 {"data": {actual fields}};解一层
            Map<String, Object> wrapper = objectMapper.readValue(json, new TypeReference<>() {});
            Object inner = wrapper.get("data");
            Map<String, Object> record = (inner instanceof Map<?, ?> m)
                    ? (Map<String, Object>) m
                    : wrapper;
            List<FieldDef> fields = parseFields(meta);
            // Week 41 复核 D1.3:formula 求值;D2:关联字段展开
            applyFormulas(fields, record);
            applyRollupAndLookup(fields, record, tenantId);
            relationResolver.expandRelations(fields, record, tenantId);
            return record;
        } catch (Exception e) {
            throw new RuntimeException("record 解析失败", e);
        }
    }

public boolean updateRecord(String collectionName, String id,
                                  Map<String, Object> data, String tenantId) {
        return updateRecord(collectionName, id, data, tenantId, null);
    }

    /**
     * R0：更新记录并写入 updated_by（同时剥离客户端伪造的归属键）。
     */
    public boolean updateRecord(String collectionName, String id,
                                  Map<String, Object> data, String tenantId, UUID actorId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        try {
            Map<String, Object> safeData = stripSystemKeys(data);
            // merge:把新 fields 合并到现有 record,避免破坏 created_by 等。
            // 现有记录来自 RECORD_PROJECTION（含系统列），合并前同样剥离，
            // 否则每次更新都会把 id/created_at/... 回写进 extra。
            Map<String, Object> existing = stripSystemKeys(getRecord(collectionName, id, tenantId));
            Map<String, Object> merged = new java.util.HashMap<>(existing);
            if (safeData != null) merged.putAll(safeData);
            // US-003:字段约束(排除自身 id,避免与自身唯一值冲突)
            // PHASE71: 传入用户实际提交的 keySet —— 否则自动字段的旧值(由 merged 带过来)
            // 会被误判为"手工写入"而 400，导致含 createdTime/createdBy 的记录无法更新。
            Map<String, Object> effective = applyFieldConstraints(
                    meta, merged, id, false, safeData == null ? java.util.Set.of() : safeData.keySet());
            String json = objectMapper.writeValueAsString(effective);
            return (actorId == null
                    ? tableManager.updateRecord(collectionName, id, json)
                    : tableManager.updateRecord(collectionName, id, json, actorId)) > 0;
        } catch (org.springframework.web.server.ResponseStatusException rse) {
            throw rse;
        } catch (Exception e) {
            throw new RuntimeException("record 序列化失败", e);
        }
    }

    public boolean deleteRecord(String collectionName, String id, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        return tableManager.deleteRecord(collectionName, id) > 0;
    }

    // ============================================================
    //  PHASE125:回收站(软删除)与版本留痕
    // ============================================================

    /**
     * 软删除并留痕(PHASE125 重载,带操作者)。
     *
     * <p>与 {@link #deleteRecord(String, String, String)} 的差别:本方法在删除前读取
     * 记录快照并写入一条 DELETE 版本,使"误删可恢复 + 变更可追溯"成为可能。
     * Controller 的删除端点应改为调用本重载。
     */
    public boolean deleteRecord(String collectionName, String id, String tenantId, java.util.UUID userId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        // 删前快照(记录不存在时 getRecord 抛 404,与既有行为一致)
        Map<String, Object> before = getRecord(collectionName, id, tenantId);
        boolean ok = tableManager.deleteRecord(collectionName, id, userId) > 0;
        if (ok && recordVersionService != null) {
            recordVersionService.record(tenantId, collectionName, id, before, before, "DELETE", userId);
        }
        return ok;
    }

    /** 回收站列表(已软删记录,按删除时间倒序)。 */
    public List<Map<String, Object>> listDeletedRecords(String collectionName, String tenantId, int limit) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String json : tableManager.listDeleted(collectionName, limit)) {
            out.add(unwrapRecord(json));
        }
        return out;
    }

    /** 恢复回收站记录,并写入 RESTORE 版本。 */
    public boolean restoreRecord(String collectionName, String id, String tenantId, java.util.UUID userId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        // 记录此刻仍在回收站中(已软删),故必须用"含已删"的查询取快照
        String json = tableManager.getRecordIncludeDeleted(collectionName, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在"));
        Map<String, Object> snapshot = unwrapRecord(json);
        boolean ok = tableManager.restoreRecord(collectionName, id) > 0;
        if (ok && recordVersionService != null) {
            recordVersionService.record(tenantId, collectionName, id, snapshot, snapshot, "RESTORE", userId);
        }
        return ok;
    }

    /**
     * 彻底删除(物理删除,<strong>不可恢复</strong>),并清理该记录的版本历史。
     *
     * <p>仅回收站的"彻底删除"使用;正常删除请走 {@link #deleteRecord}。
     */
    public boolean hardDeleteRecord(String collectionName, String id, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        boolean ok = tableManager.hardDeleteRecord(collectionName, id) > 0;
        if (ok && recordVersionService != null) {
            recordVersionService.deleteVersions(tenantId, collectionName, id);
        }
        return ok;
    }

    /** 清空回收站:物理删除全部已软删记录,并清理各自的版本历史。 */
    public int clearRecycleBin(String collectionName, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        int removed = 0;
        for (String json : tableManager.listDeleted(collectionName, 500)) {
            Map<String, Object> rec = unwrapRecord(json);
            Object rid = rec.get("id");
            if (rid == null) continue;
            String id = String.valueOf(rid);
            if (tableManager.hardDeleteRecord(collectionName, id) > 0) {
                if (recordVersionService != null) {
                    recordVersionService.deleteVersions(tenantId, collectionName, id);
                }
                removed++;
            }
        }
        return removed;
    }

    /**
     * 解包记录 JSON:DB 存 {@code {"data": {...}}} 时取内层,否则整体返回。
     *
     * <p><b>必须保留 id</b>:{@code listDeleted} 返回的 JSON 由
     * {@code jsonb_set(extra,'{id}',...)} 在<strong>外层</strong>注入 id,
     * 而 data 内层没有 —— 若只取内层会丢失 id,导致恢复/彻底删除无法定位记录。
     */
    private Map<String, Object> unwrapRecord(String json) {
        try {
            Map<String, Object> wrapper = objectMapper.readValue(json, new TypeReference<>() {});
            Object inner = wrapper.get("data");
            Map<String, Object> record = (inner instanceof Map<?, ?> m)
                    ? new java.util.HashMap<>((Map<String, Object>) m)
                    : new java.util.HashMap<>(wrapper);
            Object id = wrapper.get("id");
            if (id != null) record.putIfAbsent("id", id);
            return record;
        } catch (Exception e) {
            return new java.util.HashMap<>();
        }
    }

    /**
     * 列出某条记录的版本历史(新 → 旧)。
     *
     * <p><b>只返回摘要,不返回完整快照</b>:列表接口若带上每条版本的 data_json 会因
     * 记录体积大而拖垮响应;完整快照由"查看指定版本"按需获取。
     *
     * @return 版本摘要列表;recordVersionService 未注入(兼容构造器)时返回空列表
     */
    public List<Map<String, Object>> listRecordVersions(String collectionName, String recordId, String tenantId) {
        if (recordVersionService == null || tenantId == null || tenantId.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (RecordVersionEntity e : recordVersionService.listVersions(tenantId, collectionName, recordId)) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("version", e.getVersion());
            m.put("operation", e.getOperation());
            m.put("changedFields", e.getChangedFields());
            m.put("changedBy", e.getChangedBy() == null ? null : e.getChangedBy().toString());
            m.put("changedAt", e.getChangedAt() == null ? null : e.getChangedAt().toString());
            out.add(m);
        }
        return out;
    }

    /**
     * 将记录回滚到指定历史版本。
     *
     * <p>流程:取该版本快照 → 整段覆盖当前记录 → 再写一条 RESTORE 版本
     * (保证"回滚"这个动作本身也留痕,可继续被回滚或审计)。
     *
     * <p><b>不写回 id</b>:快照里的 id 是 JSON 注入的业务字段,而物理表 id 是主键列;
     * 写回会造成冗余/混淆,故覆盖前移除。
     */
    public boolean restoreRecordVersion(String collectionName, String recordId, int version,
                                        String tenantId, java.util.UUID userId) {
        if (recordVersionService == null) {
            throw new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED, "版本服务未启用");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "租户上下文缺失，拒绝访问");
        }
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        Map<String, Object> snapshot = recordVersionService
                .getVersionSnapshot(tenantId, collectionName, recordId, version)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在"));
        snapshot.remove("id");
        try {
            String json = objectMapper.writeValueAsString(snapshot);
            boolean ok = tableManager.updateRecord(collectionName, recordId, json) > 0;
            if (ok) {
                recordVersionService.record(tenantId, collectionName, recordId,
                        snapshot, snapshot, "RESTORE", userId);
            }
            return ok;
        } catch (Exception e) {
            throw new RuntimeException("版本回滚失败", e);
        }
    }

    /**
     * 删除 collection 元数据 + 物理表(Week 41 B3 修复).
     *
     * <p>原 delete 端点只返回 "deleted (mark only)" 假成功,物理表残留在 schema,
     * 长期积累会污染 schema 并影响 ER 图统计。
     *
     * <p>顺序与失败语义(报告 3.3 建议):
     * <ol>
     *   <li>先删元数据(主流程不可逆)</li>
     *   <li>再删物理表(失败仅记日志,不回滚元数据 — 元数据已删,残留表危害小于元数据残留)</li>
     * </ol>
     */
    @Transactional
    public boolean deleteMeta(String collectionName, String tenantId) {
        CollectionMetaEntity meta = get(collectionName, tenantId);
        // 1. 删元数据(主流程)
        long deleted = repository.deleteByName(collectionName);
        if (deleted == 0) {
            // 已被并发删除 — 视为幂等成功
            return false;
        }
        // 2. 删物理表(失败仅记日志,不抛)
        try {
            tableManager.dropTable(collectionName);
        } catch (Exception e) {
            // 记录日志但不抛 — 元数据已删,残留物理表可由运维清理
            org.slf4j.LoggerFactory.getLogger(CollectionService.class)
                    .warn("collection {} 元数据已删,物理表清理失败: {}", collectionName, e.getMessage());
        }
        return true;
    }

    /**
     * 批量插入记录 (W3)。
     *
     * @return 成功插入的数量
     */
    @Transactional
    public int batchInsert(String collectionName, List<Map<String, Object>> dataList, String tenantId) {
        return batchInsert(collectionName, dataList, tenantId, null);
    }

    /** R0：批量插入，所有记录 created_by = 当前操作者。 */
    @Transactional
    public int batchInsert(String collectionName, List<Map<String, Object>> dataList,
                           String tenantId, UUID actorId) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        List<FieldDef> fields = parseFields(meta);
        int count = 0;
        for (Map<String, Object> data : dataList) {
            UUID id = UUID.randomUUID();
            String json = serializeRecord(stripSystemKeys(data), fields);
            if (actorId == null) {
                tableManager.insertRecord(collectionName, id.toString(), json);
            } else {
                tableManager.insertRecord(collectionName, id.toString(), json, actorId);
            }
            count++;
        }
        return count;
    }

    /**
     * 批量更新记录 (W3)。
     *
     * @return 成功更新的 ID 列表
     */
    @Transactional
    public List<String> batchUpdate(String collectionName, List<BatchUpdateItem> items, String tenantId) {
        return batchUpdate(collectionName, items, tenantId, null);
    }

    /** R0：批量更新，所有记录 updated_by = 当前操作者。 */
    @Transactional
    public List<String> batchUpdate(String collectionName, List<BatchUpdateItem> items,
                                    String tenantId, UUID actorId) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        List<FieldDef> fields = parseFields(meta);
        List<String> updatedIds = new ArrayList<>();
        for (BatchUpdateItem item : items) {
            if (updateRecordInternal(collectionName, item.id(), item.data(), fields, actorId)) {
                updatedIds.add(item.id());
            }
        }
        return updatedIds;
    }

    /**
     * 批量删除记录 (W3)。
     *
     * @return 成功删除的数量
     */
    @Transactional
    public int batchDelete(String collectionName, List<String> ids, String tenantId) {
        return batchDelete(collectionName, ids, tenantId, null);
    }

    /** R0：批量软删，所有记录 deleted_by = 当前操作者。 */
    @Transactional
    public int batchDelete(String collectionName, List<String> ids, String tenantId, UUID actorId) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        int count = 0;
        for (String id : ids) {
            int n = actorId == null
                    ? tableManager.deleteRecord(collectionName, id)
                    : tableManager.deleteRecord(collectionName, id, actorId);
            if (n > 0) count++;
        }
        return count;
    }

    /**
     * R2-B: 聚合查询 — 委托给 DynamicTableManager.aggregate。
     */
    public List<Map<String, Object>> aggregate(
            String collectionName,
            List<String> groupByFields,
            List<DynamicTableManager.AggSpec> aggSpecs,
            List<FilterRule> filters,
            String tenantId
    ) {
        CollectionMetaEntity meta = get(collectionName);
        if (!meta.getTenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该 collection");
        }
        return tableManager.aggregate(collectionName, groupByFields, aggSpecs, filters);
    }

    private boolean updateRecordInternal(String collectionName, String id, Map<String, Object> data,
                                         List<FieldDef> fields, UUID actorId) {
        String json = serializeRecord(stripSystemKeys(data), fields);
        return (actorId == null
                ? tableManager.updateRecord(collectionName, id, json)
                : tableManager.updateRecord(collectionName, id, json, actorId)) > 0;
    }

    private String serializeRecord(Map<String, Object> data, List<FieldDef> fields) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            return mapper.writeValueAsString(data);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "序列化失败：" + e.getMessage());
        }
    }

    public record BatchUpdateItem(String id, Map<String, Object> data) {}

}
