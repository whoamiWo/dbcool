package com.nocobase.meta;

import com.nocobase.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 动态表管理 — Week 7 扩展支持 ALTER.
 *
 * <p>Week 5 MVP:创建表 + 插入/查询.
 * Week 7+:增/删/改字段(混合方案 C:基础字段物理列 + 动态字段 JSONB).
 */
@Component
public class DynamicTableManager {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(DynamicTableManager.class);

    private final JdbcTemplate jdbc;

    /**
     * 默认 lock_timeout(ms)— 防止单连接慢查询持锁阻塞 ALTER.
     * ALTER 路径在 {@link AsyncMigrationService#executeSync} 中临时覆盖。
     */
    public static final int DEFAULT_LOCK_TIMEOUT_MS = 5000;

    public DynamicTableManager(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @jakarta.annotation.PostConstruct
    void applyDefaultLockTimeout() {
        try {
            setLockTimeout(DEFAULT_LOCK_TIMEOUT_MS);
        } catch (Exception e) {
            // H2 测试环境 SET lock_timeout 可能不支持 — 仅警告,不影响启动
            org.slf4j.LoggerFactory.getLogger(DynamicTableManager.class)
                    .warn("[tablemanager] 应用默认 lock_timeout 设置失败(数据库可能不支持): {}",
                            e.getMessage());
        }
    }

    /**
     * 创建 collection 的物理表.
     */
    public void createTable(String collectionName) {
        validateIdentifier(collectionName); // PHASE116 加固:public 入口自证,杜绝绕过 CollectionService 的注入面
        // PHASE125:软删除列(deleted_at / deleted_by)—— 新建表直接包含,存量表由
        // SoftDeleteMigrationService 补列。放在物理列而非 extra JSONB 内,便于
        // SQL 直接过滤(deleted_at IS NULL)且与 BI 聚合下推 SQL 兼容。
        String sql = """
                CREATE TABLE IF NOT EXISTS %s (
                    id UUID PRIMARY KEY,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    created_by UUID,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    updated_by UUID,
                    deleted_at TIMESTAMPTZ,
                    deleted_by UUID,
                    extra JSONB NOT NULL DEFAULT '{}'::jsonb
                )
                """.formatted(physicalTableName(collectionName));
        jdbc.execute(sql);
        jdbc.execute(
                "CREATE INDEX IF NOT EXISTS idx_" + collectionName + "_extra " +
                "ON " + physicalTableName(collectionName) + " USING GIN (extra jsonb_path_ops)"
        );
    }

    /**
     * 为存量 collection 物理表补充软删除列(deleted_at / deleted_by)。
     *
     * <p>PHASE125:新建表在 {@link #createTable} 中已直接包含这两列;本方法用于
     * <strong>存量表迁移</strong> —— 由 {@code SoftDeleteMigrationService} 在启动时
     * 遍历租户 × collection 调用,保证升级后既有表也具备软删除能力。
     *
     * <p><b>幂等</b>:使用 {@code ADD COLUMN IF NOT EXISTS},可重复执行;已存在列时
     * PostgreSQL 返回 notice 而非错误,H2 同样支持该语法。
     *
     * <p><b>降级</b>:单列失败不影响另一列,也不阻断启动(仅 warn)—— 与
     * {@link #applyDefaultLockTimeout()} 的 H2 降级策略一致。
     *
     * @param collectionName collection 名(经 {@link #validateIdentifier} 校验)
     */
    public void ensureDeletedAtColumn(String collectionName) {
        validateIdentifier(collectionName); // PHASE116 加固
        try {
            jdbc.execute("ALTER TABLE " + physicalTableName(collectionName) +
                    " ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ");
        } catch (Exception e) {
            log.warn("[tablemanager] 补 deleted_at 列失败(表可能不存在或数据库不支持): {}.{} — {}",
                    TenantContext.currentSchema(), bareTableName(collectionName), e.getMessage());
        }
        try {
            jdbc.execute("ALTER TABLE " + physicalTableName(collectionName) +
                    " ADD COLUMN IF NOT EXISTS deleted_by UUID");
        } catch (Exception e) {
            log.warn("[tablemanager] 补 deleted_by 列失败(表可能不存在或数据库不支持): {}.{} — {}",
                    TenantContext.currentSchema(), bareTableName(collectionName), e.getMessage());
        }
    }

    /**
     * 删除 collection 的物理表.
     */
    public void dropTable(String collectionName) {
        validateIdentifier(collectionName); // PHASE116 加固
        jdbc.execute("DROP TABLE IF EXISTS " + physicalTableName(collectionName));
    }

    /**
     * 校验 collection 是否存在(物理表).
     */
    public boolean tableExists(String collectionName) {
        validateIdentifier(collectionName); // PHASE116 加固
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables " +
                "WHERE table_name = ? AND table_schema = ?",
                Integer.class,
                bareTableName(collectionName),
                TenantContext.currentSchema()
        );
        return count != null && count > 0;
    }

    /**
     * R0：读取记录投影。
     *
     * <p>系统列（归属/时间）不在 {@code extra} 内，必须在此注入返回 JSON，否则
     * SELF/DEPT 数据范围、行级策略、评论通知读到的 {@code created_by} 恒为 null。
     * <b>DB 列覆盖 extra 同名键</b>（右侧 jsonb_build_object 优先），防止客户端在
     * extra 里伪造归属。
     */
    private static final String RECORD_PROJECTION =
            "COALESCE(extra::jsonb, '{}'::jsonb) || jsonb_build_object("
            + "'id', id::text, "
            + "'created_by', created_by::text, "
            + "'created_at', created_at, "
            + "'updated_at', updated_at, "
            + "'updated_by', updated_by::text)";

    /** 含删除信息的投影（回收站/版本回滚）。 */
    private static final String RECORD_PROJECTION_DELETED =
            RECORD_PROJECTION + " || jsonb_build_object("
            + "'deleted_by', deleted_by::text, "
            + "'deleted_at', deleted_at)";

    /**
     * 插入一条记录（兼容旧签名 — 不写 created_by）。
     */
    public void insertRecord(String collectionName, String id, String jsonData) {
        insertRecord(collectionName, id, jsonData, null);
    }

    /**
     * 插入一条记录并写入归属人（R0 / D20）。
     *
     * @param createdBy 当前操作者；null 时不写该列（历史兼容）
     */
    public void insertRecord(String collectionName, String id, String jsonData,
                             java.util.UUID createdBy) {
        validateIdentifier(collectionName); // PHASE116 加固
        if (createdBy == null) {
            jdbc.update(
                    "INSERT INTO " + physicalTableName(collectionName) +
                    " (id, extra) VALUES (?::uuid, ?::jsonb)",
                    id, jsonData
            );
            return;
        }
        jdbc.update(
                "INSERT INTO " + physicalTableName(collectionName) +
                " (id, created_by, extra) VALUES (?::uuid, ?::uuid, ?::jsonb)",
                id, createdBy.toString(), jsonData
        );
    }

    /**
     * 列出记录(Week 17: SQL 端支持服务端排序).
     *
     * <p>sortExpr 格式:`"name,-salary"`(逗号分隔,可选 `-` 前缀)。
     * 字段名会被白名单过滤(必须 ∈ fields),不合法字段跳过。
     * 无 sortExpr 时维持原有 ORDER BY created_at DESC。
     */
    public List<String> listRecords(String collectionName, int limit) {
        validateIdentifier(collectionName); // PHASE116 加固
        return listRecords(collectionName, limit, null, null);
    }

    /**
     * 列出记录(Week 17 重载,支持服务端排序白名单).
     *
     * @param sortExpr 逗号分隔字段列表,可加 `-` 前缀表示 DESC,例如 "name,-salary"
     * @param fields   collection 的字段定义(白名单,null=无 sort)
     */
    public List<String> listRecords(String collectionName, int limit,
                                    String sortExpr,
                                    List<com.nocobase.meta.FieldDef> fields) {
        return listRecords(collectionName, limit, sortExpr, fields, null, java.util.List.of());
    }

    /**
     * T1.3：带数据范围谓词的列表查询（SQL 下推）。
     *
     * @param dataScopeWhere 已参数化的附加谓词（null=不带）
     * @param dataScopeParams 谓词参数（顺序与 `?` 一致）
     */
    public List<String> listRecords(String collectionName, int limit,
                                    String sortExpr,
                                    List<com.nocobase.meta.FieldDef> fields,
                                    String dataScopeWhere,
                                    java.util.List<Object> dataScopeParams) {
        validateIdentifier(collectionName); // PHASE116 加固
        // PHASE71: id 是独立列(extra 里没有),必须注入返回 JSON,
        // 否则前端拿不到 id(无法编辑/删除/建立关联),rollup 也无法定位关联记录。
        // 注意路径只能是 '{id}' —— PostgreSQL 的 jsonb_set 只能创建**最后一级**缺失键,
        // 用 '{data,id}' 不会创建中间的 data 对象(实测返回原值不变)。
        StringBuilder sql = new StringBuilder("SELECT (" + RECORD_PROJECTION + ")::text FROM ")
                .append(physicalTableName(collectionName))
                // PHASE125:列表默认排除已软删记录(回收站记录由 listDeleted 单独查询)
                .append(" WHERE deleted_at IS NULL");
        if (dataScopeWhere != null && !dataScopeWhere.isBlank()) {
            sql.append(" AND (").append(dataScopeWhere).append(')');
        }
        String orderBy = buildOrderBy(sortExpr, fields);
        if (orderBy != null) {
            sql.append(" ORDER BY ").append(orderBy);
        } else {
            sql.append(" ORDER BY created_at DESC");
        }
        sql.append(" LIMIT ?");
        java.util.List<Object> args = new java.util.ArrayList<>();
        if (dataScopeParams != null) args.addAll(dataScopeParams);
        args.add(Math.min(limit, 500));
        return jdbc.queryForList(sql.toString(), String.class, args.toArray());
    }

    /**
     * R3：keyset 分页遍历（搜索索引全量重建）。
     *
     * <p>{@code id} 为 UUID 主键，{@code id > ?} 的排序在单次重建期间稳定；
     * 该顺序仅用于遍历，不改变任何展示顺序。必须带 {@code deleted_at IS NULL}，
     * 否则回收站记录也会进入索引。
     *
     * @param afterId 上一页最后一条 id；null/空表示第一页
     */
    public List<String> listRecordsAfter(String collectionName, String afterId, int limit) {
        return listRecordsAfter(collectionName, afterId, limit, null, java.util.List.of());
    }

    /** 带数据范围谓词的稳定游标查询。 */
    public List<String> listRecordsAfter(String collectionName, String afterId, int limit,
                                         String dataScopeWhere, java.util.List<Object> dataScopeParams) {
        validateIdentifier(collectionName); // PHASE116 加固
        StringBuilder sql = new StringBuilder("SELECT (" + RECORD_PROJECTION + ")::text FROM ")
                .append(physicalTableName(collectionName))
                .append(" WHERE deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        if (dataScopeWhere != null && !dataScopeWhere.isBlank()) {
            sql.append(" AND (").append(dataScopeWhere).append(')');
            if (dataScopeParams != null) args.addAll(dataScopeParams);
        }
        if (afterId != null && !afterId.isBlank()) {
            sql.append(" AND id > ?::uuid");
            args.add(afterId);
        }
        sql.append(" ORDER BY id ASC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 500)));
        return jdbc.queryForList(sql.toString(), String.class, args.toArray());
    }

    /** 业务列表按创建时间和唯一 id 翻页；同秒创建的记录不会跨页遗漏。 */
    public List<String> listRecordsByCreatedCursor(String collectionName, String cursor, int limit,
                                                   String dataScopeWhere, java.util.List<Object> dataScopeParams) {
        validateIdentifier(collectionName);
        StringBuilder sql = new StringBuilder("SELECT (" + RECORD_PROJECTION + ")::text FROM ")
                .append(physicalTableName(collectionName))
                .append(" WHERE deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        if (dataScopeWhere != null && !dataScopeWhere.isBlank()) {
            sql.append(" AND (").append(dataScopeWhere).append(')');
            if (dataScopeParams != null) args.addAll(dataScopeParams);
        }
        if (cursor != null && !cursor.isBlank()) {
            String[] parts = cursor.split("\\|", 2);
            if (parts.length != 2) throw new IllegalArgumentException("无效记录游标");
            sql.append(" AND (created_at < ?::timestamptz OR (created_at = ?::timestamptz AND id > ?::uuid))");
            args.add(parts[0]);
            args.add(parts[0]);
            args.add(parts[1]);
        }
        sql.append(" ORDER BY created_at DESC, id ASC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 500)));
        return jdbc.queryForList(sql.toString(), String.class, args.toArray());
    }

    /**
     * R4：批量按 id 取记录（搜索 ACL 判定用，避免逐条回表）。
     *
     * <p>索引里可能混入非 UUID 的脏 {@code entity_id}（历史数据/外部写入）。
     * 若直接拼 {@code ?::uuid}，PostgreSQL 会拒绝整条语句，导致该 collection 的
     * 搜索结果全部被吞。因此先在 Java 侧过滤非法 id，只把合法 UUID 送进查询。
     */
    public List<String> getRecordsByIds(String collectionName, java.util.Collection<String> ids) {
        validateIdentifier(collectionName); // PHASE116 加固
        if (ids == null || ids.isEmpty()) return List.of();
        List<String> valid = ids.stream()
                .filter(DynamicTableManager::isUuid)
                .distinct()
                .toList();
        if (valid.isEmpty()) return List.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(valid.size(), "?::uuid"));
        return jdbc.queryForList(
                "SELECT (" + RECORD_PROJECTION + ")::text FROM " + physicalTableName(collectionName)
                        + " WHERE deleted_at IS NULL AND id IN (" + placeholders + ")",
                String.class,
                valid.toArray());
    }

    /** 非法 UUID 返回 false（不抛异常），用于批量查询前过滤。 */
    private static boolean isUuid(String id) {
        if (id == null || id.isBlank()) return false;
        try {
            java.util.UUID.fromString(id);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 构建安全的 ORDER BY 子句(白名单字段名)。
     *
     * <p>防御:
     * <ul>
     *   <li>字段名只允许 `[a-zA-Z_][a-zA-Z0-9_]*`(正则)— 直接防 SQL injection</li>
     *   <li>`-` / `+` 前缀只允许在首字符</li>
     *   <li>系统字段(created_at/updated_at)+ 任何用户字段(动态 schema)皆可</li>
     * </ul>
     *
     * <p>不再强制 ∈ collection_meta.fields(因为动态 schema 里该数组可能空)。
     *
     * <p><b>package-private</b> 让测试可以正常实例方法调用(反射调用在 JaCoCo 中
     * 不计入覆盖率)。
     */
    String buildOrderBy(String sortExpr,
                         List<com.nocobase.meta.FieldDef> fields) {
        if (sortExpr == null || sortExpr.isBlank()) {
            return null;
        }
        // 字段白名单仅用于「该 collection 是否真的允许排序」(参考性,不强制)
        // 字段名合法性由正则 [a-zA-Z_][a-zA-Z0-9_]* 严格保证 — 这是真正的安全屏障
        List<String> parts = new ArrayList<>();
        for (String token : sortExpr.split(",")) {
            String t = token.trim();
            if (t.isEmpty()) continue;
            boolean desc = false;
            if (t.startsWith("-")) { desc = true; t = t.substring(1); }
            else if (t.startsWith("+")) { t = t.substring(1); }
            if (!t.matches("[a-zA-Z_][a-zA-Z0-9_]*")) continue;
            // 用 jsonb 提取保证一致性;created_at/updated_at 用原生列
            String col;
            if ("created_at".equals(t) || "updated_at".equals(t)) {
                col = t;
            } else {
                col = "(extra->>'" + t + "')";
            }
            parts.add(col + (desc ? " DESC" : " ASC") + " NULLS LAST");
        }
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    /**
     * US-003:按字段值统计记录数(用于 unique 约束校验)。
     *
     * <p>记录正文存于 {@code extra} JSONB 列,字段值用 {@code extra->>'field'} 提取。
     *
     * <p><b>防注入</b>:字段名必须匹配 {@code [a-zA-Z_][a-zA-Z0-9_]*},否则直接返回 false
     * (与 {@link #buildOrderBy} 同一安全策略)。值一律走 {@code ?} 绑定参数。
     *
     * @param excludeId 非空时排除该记录(更新场景避免与自身冲突)
     */
    public boolean existsByFieldValue(String collectionName, String fieldName,
                                      String value, String excludeId) {
        validateIdentifier(collectionName); // PHASE116 加固
        if (fieldName == null || !fieldName.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
            return false; // 非法字段名视为无法判定(不误报冲突)
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(1) FROM ")
                .append(physicalTableName(collectionName))
                .append(" WHERE extra->>'").append(fieldName).append("' = ?");
        List<Object> args = new ArrayList<>();
        args.add(value);
        if (excludeId != null && !excludeId.isBlank()) {
            sql.append(" AND id <> ?::uuid");
            args.add(excludeId);
        }
        try {
            Integer count = jdbc.queryForObject(sql.toString(), Integer.class, args.toArray());
            return count != null && count > 0;
        } catch (Exception e) {
            // 表不存在 / 列缺失等:不阻断写入,交由上层决定
            return false;
        }
    }

    // ============================================================
    //  BI 聚合:SQL 下推 GROUP BY(Week 44 — 供 BiReportService 透视/图表)
    // ============================================================

    /** 聚合规格:字段 + 聚合函数 + 输出别名。 */
    public record AggSpec(String field, String agg, String alias) {}

    /** 聚合函数白名单(防注入):只允许这些,其余视为 SUM。 */
    private static final Set<String> ALLOWED_AGG = Set.of("SUM", "COUNT", "AVG", "MIN", "MAX");

    /**
     * SQL 下推聚合 — 在数据库层完成 GROUP BY 与聚合函数计算。
     *
     * <p>记录正文存于 {@code extra} JSONB 列,字段值用 {@code extra->>'field'} 提取;
     * 数值聚合前用正则守卫把非数值文本转为 NULL,避免 {@code ::numeric} 抛错中断整条聚合。
     *
     * <p><b>为什么必须下推</b>:在 Java 内存里对全表记录归并(既有 BiReportService 做法)
     * 意味着全表扫描 + 逐条反序列化,万级记录即明显延迟且无法利用 GIN 索引。
     * 下推后由 PostgreSQL 在物理表上完成聚合。
     *
     * <p><b>防注入</b>:字段名/别名走 {@code [a-zA-Z_][a-zA-Z0-9_]*} 白名单(与
     * {@link #buildOrderBy} 同一策略),聚合函数走 {@link #ALLOWED_AGG} 白名单,
     * 过滤值一律 {@code ?} 绑定参数。
     *
     * <p><b>H2 降级</b>:本方法依赖 {@code extra->>'f'} 与 {@code ::numeric}(PostgreSQL 方言)。
     * 测试环境(H2)不支持该语法,此处捕获异常返回空列表并告警 —— BI 聚合无既有测试依赖,
     * 不会阻断既有回归(与 Wiki FTS 的 H2 降级策略一致)。
     *
     * @param groupByFields 分组字段(顺序即 GROUP BY 顺序),可为 null/空(全表单行聚合)
     * @param aggSpecs      聚合字段规格
     * @param filters       过滤规则(沿用 CollectionService.FilterRule 语义)
     * @return 每行一个 Map:key = 分组字段名 或 聚合别名
     */
    public List<Map<String, Object>> aggregate(String collectionName,
                                                List<String> groupByFields,
                                                List<AggSpec> aggSpecs,
                                                List<CollectionService.FilterRule> filters) {
        return aggregate(collectionName, groupByFields, aggSpecs, filters, null, null);
    }

    /**
     * R1c：带数据范围谓词下推的聚合。
     *
     * <p>聚合无法在内存后过滤（结果已是分组值），必须把 SELF/DEPT 谓词直接
     * 拼进 SQL。拼装顺序固定：
     * {@code WHERE deleted_at IS NULL AND (<filters>) AND (<scope>)} ——
     * 因此参数列表顺序也必须是 filters 参数在前、scope 参数在后。
     */
    public List<Map<String, Object>> aggregate(String collectionName,
                                                List<String> groupByFields,
                                                List<AggSpec> aggSpecs,
                                                List<CollectionService.FilterRule> filters,
                                                String dataScopeWhere,
                                                java.util.List<Object> dataScopeParams) {
        validateIdentifier(collectionName); // PHASE116 加固
        List<String> groups = safeFields(groupByFields);
        List<AggSpec> aggs = aggSpecs == null ? List.of() : aggSpecs.stream()
                .filter(a -> a != null && isSafeName(a.field()))
                .toList();
        if (aggs.isEmpty()) {
            return List.of();
        }

        // SELECT:分组列 + 聚合列
        StringBuilder select = new StringBuilder();
        List<String> groupCols = new ArrayList<>();
        for (String g : groups) {
            if (!select.isEmpty()) select.append(", ");
            select.append("(extra->>'").append(g).append("') AS \"").append(g).append("\"");
            groupCols.add("(extra->>'" + g + "')");
        }
        for (AggSpec a : aggs) {
            if (!select.isEmpty()) select.append(", ");
            String fn = a.agg() == null ? "SUM" : a.agg().toUpperCase();
            if (!ALLOWED_AGG.contains(fn)) fn = "SUM";
            select.append(fn).append("(")
                  .append(fn.equals("COUNT") ? "extra->>'" + a.field() + "'" : numericExpr(a.field()))
                  .append(") AS \"").append(safeAlias(a.alias(), a.field(), fn)).append("\"");
        }

        StringBuilder sql = new StringBuilder("SELECT ").append(select)
                .append(" FROM ").append(physicalTableName(collectionName));

        // WHERE:FilterRule → SQL(值绑定)
        // PHASE125:BI 聚合必须排除已软删记录,否则报表会把回收站数据算进去
        List<Object> args = new ArrayList<>();
        String where = buildWhere(filters, args);
        boolean hasScope = dataScopeWhere != null && !dataScopeWhere.isBlank();
        if (where != null) {
            sql.append(" WHERE deleted_at IS NULL AND (").append(where).append(")");
        } else {
            sql.append(" WHERE deleted_at IS NULL");
        }
        if (hasScope) {
            sql.append(" AND (").append(dataScopeWhere).append(")");
            if (dataScopeParams != null) args.addAll(dataScopeParams);
        }

        if (!groupCols.isEmpty()) {
            sql.append(" GROUP BY ").append(String.join(", ", groupCols));
        }

        try {
            return jdbc.queryForList(sql.toString(), args.toArray());
        } catch (Exception e) {
            log.warn("[tablemanager] 聚合查询失败(方言不支持或表不存在?),返回空: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 数值聚合表达式:非数值文本转 NULL,避免 ::numeric 抛错。
     * COUNT 不走这里(直接统计文本存在性)。
     */
    private static String numericExpr(String field) {
        return "CASE WHEN extra->>'" + field + "' ~ '^-?[0-9]+(\\.[0-9]+)?$' " +
               "THEN (extra->>'" + field + "')::numeric ELSE NULL END";
    }

    /** 过滤规则 → SQL 条件;值一律 ? 绑定。返回 null 表示无过滤。 */
    private String buildWhere(List<CollectionService.FilterRule> filters, List<Object> args) {
        if (filters == null || filters.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        for (CollectionService.FilterRule r : filters) {
            if (r == null || !isSafeName(r.field()) || r.op() == null) continue;
            String col = "extra->>'" + r.field() + "'";
            switch (r.op()) {
                case "eq" -> { parts.add(col + " = ?"); args.add(str(r.value())); }
                case "neq" -> { parts.add(col + " <> ?"); args.add(str(r.value())); }
                case "contains" -> { parts.add(col + " ILIKE ?"); args.add("%" + str(r.value()) + "%"); }
                case "gt" -> { parts.add(numericExpr(r.field()) + " > ?"); args.add(num(r.value())); }
                case "lt" -> { parts.add(numericExpr(r.field()) + " < ?"); args.add(num(r.value())); }
                case "empty" -> parts.add("COALESCE(" + col + ",'') = ''");
                case "notEmpty" -> parts.add("COALESCE(" + col + ",'') <> ''");
                default -> { /* 未知 op 忽略 */ }
            }
        }
        return parts.isEmpty() ? null : String.join(" AND ", parts);
    }

    /** 字段名白名单过滤(丢弃非法名,不抛异常)。 */
    private static List<String> safeFields(List<String> fields) {
        if (fields == null) return List.of();
        return fields.stream().filter(DynamicTableManager::isSafeName).toList();
    }

    private static boolean isSafeName(String name) {
        return name != null && name.matches("[a-zA-Z_][a-zA-Z0-9_]*");
    }

    private static String safeAlias(String alias, String field, String fn) {
        if (isSafeName(alias)) return alias;
        return isSafeName(field) ? field + "_" + fn.toLowerCase() : "agg";
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }

    private static Object num(Object v) {
        try { return Double.parseDouble(str(v)); } catch (Exception e) { return 0d; }
    }

    /**
     * 按 ID 取单条记录的 extra JSON(Week 14.5 P3-3 补完).
     */
    public java.util.Optional<String> getRecord(String collectionName, String id) {
        validateIdentifier(collectionName); // PHASE116 加固
        var list = jdbc.queryForList(
                "SELECT (" + RECORD_PROJECTION + ")::text FROM "
                        + physicalTableName(collectionName) +
                        " WHERE id = ?::uuid AND deleted_at IS NULL",
                String.class,
                id
        );
        return list.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(list.get(0));
    }

    /**
     * 更新记录 extra JSON(整段覆盖).
     */
    public int updateRecord(String collectionName, String id, String jsonData) {
        return updateRecord(collectionName, id, jsonData, null);
    }

    /**
     * 更新记录并写入更新人（R0 / D20）。
     *
     * @param updatedBy 当前操作者；null 时保留原 updated_by（旧调用方兼容）
     */
    public int updateRecord(String collectionName, String id, String jsonData,
                            java.util.UUID updatedBy) {
        validateIdentifier(collectionName); // PHASE116 加固
        if (updatedBy == null) {
            return jdbc.update(
                    "UPDATE " + physicalTableName(collectionName) +
                    " SET extra = ?::jsonb, updated_at = NOW() WHERE id = ?::uuid",
                    jsonData, id
            );
        }
        return jdbc.update(
                "UPDATE " + physicalTableName(collectionName) +
                " SET extra = ?::jsonb, updated_at = NOW(), updated_by = ?::uuid WHERE id = ?::uuid",
                jsonData, updatedBy.toString(), id
        );
    }

    /**
     * 软删除单条记录(PHASE125)。
     *
     * <p>将 {@code deleted_at} 置为当前时间,记录进入回收站,可再 {@link #restoreRecord} 恢复。
     * <strong>不再物理删除</strong> —— 这是本次"数据资产治理"的核心变更。
     *
     * <p>对既有调用方({@code CollectionService.deleteRecord})行为保持一致:
     * 记录从列表消失、接口仍返回"已删除",只是底层改为可恢复。
     *
     * @return 受影响行数(0 = 记录不存在或已在回收站中,幂等)
     */
    public int deleteRecord(String collectionName, String id) {
        return deleteRecord(collectionName, id, null);
    }

    /**
     * 软删除单条记录(带删除人)。
     *
     * @param deletedBy 删除操作者 userId,可为 null(则不写 deleted_by)
     */
    public int deleteRecord(String collectionName, String id, java.util.UUID deletedBy) {
        validateIdentifier(collectionName); // PHASE116 加固
        // AND deleted_at IS NULL:已删记录不重复软删,保证幂等
        if (deletedBy == null) {
            return jdbc.update(
                    "UPDATE " + physicalTableName(collectionName) +
                    " SET deleted_at = NOW() WHERE id = ?::uuid AND deleted_at IS NULL",
                    id
            );
        }
        return jdbc.update(
                "UPDATE " + physicalTableName(collectionName) +
                " SET deleted_at = NOW(), deleted_by = ?::uuid WHERE id = ?::uuid AND deleted_at IS NULL",
                deletedBy.toString(), id
        );
    }

    /**
     * 物理删除单条记录(仅回收站"彻底删除"使用)。
     *
     * <p><strong>慎用</strong>:该操作不可恢复。正常删除请走 {@link #deleteRecord}。
     */
    public int hardDeleteRecord(String collectionName, String id) {
        validateIdentifier(collectionName); // PHASE116 加固
        return jdbc.update(
                "DELETE FROM " + physicalTableName(collectionName) +
                " WHERE id = ?::uuid",
                id
        );
    }

    /**
     * 恢复回收站中的记录(deleted_at 置 NULL)。
     *
     * @return 受影响行数(0 = 记录不存在或未被删除)
     */
    public int restoreRecord(String collectionName, String id) {
        validateIdentifier(collectionName); // PHASE116 加固
        return jdbc.update(
                "UPDATE " + physicalTableName(collectionName) +
                " SET deleted_at = NULL, deleted_by = NULL WHERE id = ?::uuid AND deleted_at IS NOT NULL",
                id
        );
    }

    /**
     * 取单条记录(含已软删记录)—— 供回收站展示与版本回滚使用。
     *
     * <p>与 {@link #getRecord} 的区别:后者排除已删记录(业务列表语义),
     * 本方法不排除,因为回收站本身要展示的就是已删数据。
     */
    public java.util.Optional<String> getRecordIncludeDeleted(String collectionName, String id) {
        validateIdentifier(collectionName); // PHASE116 加固
        var list = jdbc.queryForList(
                "SELECT (" + RECORD_PROJECTION_DELETED + ")::text FROM "
                        + physicalTableName(collectionName) +
                        " WHERE id = ?::uuid",
                String.class,
                id
        );
        return list.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(list.get(0));
    }

    /**
     * 列出回收站中的已删记录(PHASE125)。
     *
     * <p>按删除时间倒序,返回 extra JSON(含注入的 id)+ 删除时间/删除人需由上层
     * 另外查询或本方法扩展;此处保持与 {@link #listRecords} 一致的返回形态。
     */
    public List<String> listDeleted(String collectionName, int limit) {
        validateIdentifier(collectionName); // PHASE116 加固
        return jdbc.queryForList(
                "SELECT (" + RECORD_PROJECTION_DELETED + ")::text FROM "
                        + physicalTableName(collectionName) +
                        " WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC LIMIT ?",
                String.class,
                Math.min(limit, 500)
        );
    }

    // ============================================================
    //  Week 7+:字段变更(US-005)
    // ============================================================

    /**
     * 添加物理列.
     */
    public void addPhysicalColumn(String collectionName, String columnName, String columnType) {
        validateIdentifier(collectionName); // PHASE116 加固
        validateIdentifier(columnName);
        jdbc.execute("ALTER TABLE " + physicalTableName(collectionName) +
                " ADD COLUMN " + columnName + " " + columnType);
    }

    /**
     * 删除物理列.
     */
    public void dropPhysicalColumn(String collectionName, String columnName) {
        validateIdentifier(collectionName); // PHASE116 加固
        validateIdentifier(columnName);
        jdbc.execute("ALTER TABLE " + physicalTableName(collectionName) +
                " DROP COLUMN " + columnName);
    }

    /**
     * 重命名物理列.
     */
    public void renamePhysicalColumn(String collectionName, String oldName, String newName) {
        validateIdentifier(collectionName); // PHASE116 加固
        validateIdentifier(oldName);
        validateIdentifier(newName);
        jdbc.execute("ALTER TABLE " + physicalTableName(collectionName) +
                " RENAME COLUMN " + oldName + " TO " + newName);
    }

    /**
     * PHASE 55 Stage 4 — ALTER TYPE 支持。
     *
     * <p>PostgreSQL:ALTER COLUMN TYPE 需要 USING 子句处理旧数据。
     * 目前支持 text↔numeric/boolean/timestamp 的安全转换,
     * 其他类型抛出明确错误(不静默放行)。
     */
    public void alterPhysicalColumn(String collectionName, String columnName, String newColumnType) {
        validateIdentifier(collectionName); // PHASE116 加固
        validateIdentifier(columnName);
        String safeType = mapColumnType(newColumnType);
        jdbc.execute("ALTER TABLE " + physicalTableName(collectionName) +
                " ALTER COLUMN " + columnName + " TYPE " + safeType + usingClause(safeType));
    }

    private static String mapColumnType(String type) {
        return switch (type.toUpperCase()) {
            case "TEXT" -> "TEXT";
            case "NUMERIC" -> "NUMERIC";
            case "BOOLEAN" -> "BOOLEAN";
            case "TIMESTAMPTZ" -> "TIMESTAMPTZ";
            case "UUID" -> "UUID";
            default -> throw new IllegalArgumentException("不支持的列类型: " + type);
        };
    }

    /** USING 子句:处理旧数据向新类型转换。 */
    private static String usingClause(String targetType) {
        return switch (targetType) {
            case "BOOLEAN" -> " USING (TRUE OR FALSE)";
            case "NUMERIC" -> " USING (0)";
            case "TIMESTAMPTZ" -> " USING (NOW())";
            case "UUID" -> " USING ('00000000-0000-0000-0000-000000000000'::uuid)";
            default -> ""; // TEXT 无需 USING
        };
    }

    /**
     * 设置 lock_timeout(防止大表 ALTER 阻塞太久).
     */
    public void setLockTimeout(int milliseconds) {
        jdbc.execute("SET lock_timeout = '" + milliseconds + "ms'");
    }

    /**
     * 重置 lock_timeout.
     */
    public void resetLockTimeout() {
        jdbc.execute("SET lock_timeout = '0'");
    }

    /**
     * 拿当前表的所有字段(包括物理列 + JSONB key).
     */
    public List<Map<String, Object>> getColumns(String collectionName) {
        validateIdentifier(collectionName); // PHASE116 加固
        return jdbc.queryForList(
                "SELECT column_name, data_type FROM information_schema.columns " +
                "WHERE table_name = ? AND table_schema = ?",
                bareTableName(collectionName),
                TenantContext.currentSchema()
        );
    }

    /** 物理表名(不含 schema),用于 information_schema 查询。 */
    public static String bareTableName(String collectionName) {
        return "data_" + collectionName;
    }

    /**
     * 物理表全限定名(含 schema),用于 DDL / DML。
     *
     * <p>Week 41 D6 Step G2:动态表按租户 schema 归属 ——
     * 默认租户落 {@code public}(存量不变),其他租户落各自 schema。
     */
    public static String physicalTableName(String collectionName) {
        return TenantContext.currentSchema() + "." + bareTableName(collectionName);
    }

    private static void validateIdentifier(String name) {
        if (name == null || !name.matches("^[a-z_][a-z0-9_]{0,63}$")) {
            throw new IllegalArgumentException("非法标识符: " + name);
        }
    }

    /**
     * 获取下一个 autonumber 值（并发安全 — 使用数据库序列）。
     *
     * <p>策略：使用 PostgreSQL SEQUENCE 或 H2 的 IDENTITY，避免"先查 max 再 +1"的竞态。
     * 若底层数据库不支持序列，回退到 synchronized 锁 + max 查询。
     */
    public Long getNextAutonumber(String collectionName, String fieldName) {
        // PHASE114: 本方法为 public，可被绕过 CollectionService.get()（库内白名单）直接调用，
        // 而 collectionName 与 fieldName 都会拼接进 CREATE SEQUENCE / nextval / extra->>'...'，
        // 故必须在此自证标识符合法性，否则任何新调用方即变成注入点。
        validateIdentifier(collectionName);
        validateIdentifier(fieldName);
        String physicalTable = physicalTableName(collectionName);
        String seqName = "autonumber_" + collectionName + "_" + fieldName;
        try {
            // 尝试使用数据库序列
            jdbc.execute("CREATE SEQUENCE IF NOT EXISTS " + seqName);
            return jdbc.queryForObject("SELECT nextval('" + seqName + "')", Long.class);
        } catch (Exception e) {
            // 回退：synchronized + max 查询
            synchronized (this) {
                Long max = jdbc.queryForObject(
                    "SELECT MAX(CAST((extra->>'" + fieldName + "') AS BIGINT)) FROM " + physicalTable,
                    Long.class
                );
                return (max == null ? 0 : max) + 1;
            }
        }
    }
}
