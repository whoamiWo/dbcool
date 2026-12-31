package com.nocobase.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 真实 PostgreSQL 验证 V86（保持部署字节不变）与 V87（精确清理 V86 默认放权）的 Flyway 迁移。
 *
 * <p>不使用 mock，也不允许 SKIP 被计为通过。
 */
@Tag("pg")
@Testcontainers(disabledWithoutDocker = true)
class V86V87MigrationPgIT {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    private Flyway flyway(String target) {
        org.flywaydb.core.api.configuration.FluentConfiguration cfg = Flyway.configure()
                .dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            cfg.target(target);
        }
        return cfg.load();
    }

    @Test
    void v86KeepsDeployedChecksumAndV87RemovesOnlyV86InsertedGrantsWithRollbackArchive() throws Exception {
        flyway("85").migrate();

        UUID preRoleId;
        UUID preActionId = UUID.randomUUID();
        UUID preRowReadId = UUID.randomUUID();
        UUID customDescActionId = UUID.randomUUID();
        try (Connection c = open();
             Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO collection_meta (id, name, title, fields, tenant_id)
                    VALUES (gen_random_uuid(), 'preexisting_docs', 'Pre Docs', '[]'::jsonb, 'tenant_default'),
                           (gen_random_uuid(), 'fresh_v86_only', 'Fresh V86', '[]'::jsonb, 'tenant_default')
                    """);
            // 管理员在 V86 前对 preexisting_docs 已手工配过与默认文案完全相同的行策略
            st.execute("""
                    INSERT INTO acl_row_policy
                        (id, tenant_id, collection, principal_type, principal_id, action,
                         expression, priority, enabled, description, created_at, updated_at)
                    VALUES
                        ('%s', 'tenant_default', 'preexisting_docs', 'role', 'user', 'read',
                         '{"field":"id","op":"not_null"}'::jsonb, 0, TRUE,
                         '默认：普通成员可查看业务数据', now() - interval '7 days', now() - interval '7 days')
                    """.formatted(preRowReadId));
            try (ResultSet rs = st.executeQuery(
                    "SELECT id FROM roles WHERE tenant_id = 'tenant_default' AND name = 'user'")) {
                assertThat(rs.next()).as("V6 应已创建 user 角色").isTrue();
                preRoleId = rs.getObject(1, UUID.class);
            }
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO acl_policies
                        (id, role_id, type, subject, action, config, data_scope_type, tenant_id, created_at)
                    VALUES (?, ?, 'ACTION', ?, ?, '{}'::jsonb, 'ALL', 'tenant_default',
                            now() - interval '7 days')
                    """)) {
                // 1) 与 V86 字段完全相同的 READ，但在 V86 之前创建
                ps.setObject(1, preActionId);
                ps.setObject(2, preRoleId);
                ps.setString(3, "preexisting_docs");
                ps.setString(4, "READ");
                ps.addBatch();
                // 2) 管理员自定义过描述/字段不完全符合默认特征的 UPDATE（模拟 V86 前配置）
                ps.setObject(1, customDescActionId);
                ps.setObject(2, preRoleId);
                ps.setString(3, "preexisting_docs");
                ps.setString(4, "UPDATE");
                ps.addBatch();
                ps.executeBatch();
            }
        }

        // 执行 V86（不执行 V87）
        flyway("86").migrate();

        Set<UUID> actionIdsAfterV86 = idsOf("SELECT id FROM acl_policies");
        Set<UUID> rowIdsAfterV86 = idsOf("SELECT id FROM acl_row_policy");
        Integer v86Checksum;
        try (Connection c = open(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT checksum, success FROM flyway_schema_history WHERE version = '86'")) {
            assertThat(rs.next()).isTrue();
            v86Checksum = rs.getInt(1);
            assertThat(rs.getBoolean(2)).isTrue();
        }
        // 与部署镜像 2.1.6-usability / 2.1.6-usability2 内 V86 字节一致（4096 字节，SHA256 c3828333...）
        assertThat(v86Checksum).isEqualTo(1271148178);

        // fresh_v86_only 的 4 个 ACTION 和 preexisting_docs 缺的 CREATE/DELETE ACTION 与 UPDATE/DELETE 行策略均由 V86 插入
        long freshActionCountBefore;
        try (Connection c = open(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT count(*) FROM acl_policies WHERE subject = 'fresh_v86_only'")) {
            rs.next();
            freshActionCountBefore = rs.getLong(1);
        }
        assertThat(freshActionCountBefore).isEqualTo(4);

        // 模拟真实目标机场景：V86 后又新增过集合（播种于 V86 窗口之后），随后部分 V86 播种集合被删除成孤儿 ACL。
        // 孤儿 ACL（V86 窗口内创建、但 collection_meta 已不存在）必须同样被 V87 清理。
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM collection_meta WHERE name = 'fresh_v86_only'");
        }
        assertThat(idsOf("SELECT id FROM acl_policies WHERE subject = 'fresh_v86_only'")).hasSize(4);

        // 执行 V87
        flyway(null).migrate();

        Set<UUID> actionIdsAfterV87 = idsOf("SELECT id FROM acl_policies");
        Set<UUID> rowIdsAfterV87 = idsOf("SELECT id FROM acl_row_policy");

        // 1. V86 前已存在的同名 ACTION / 行策略原封不动保留
        assertThat(actionIdsAfterV87).contains(preActionId, customDescActionId);
        assertThat(rowIdsAfterV87).contains(preRowReadId);

        // 2. V86 对 fresh_v86_only 新增的 4 个 ACTION 全部被精确撤销；行策略新增项全部撤销
        Set<UUID> removedActionIds = new HashSet<>(actionIdsAfterV86);
        removedActionIds.removeAll(actionIdsAfterV87);
        assertThat(removedActionIds).hasSize(6); // 孤儿 fresh 4（含 collection_meta 已删项）+ preexisting CREATE/DELETE 2
        assertThat(idsOf("SELECT id FROM acl_policies WHERE subject = 'fresh_v86_only'")).isEmpty();
        assertThat(actionIdsAfterV87).hasSize(actionIdsAfterV86.size() - removedActionIds.size());

        Set<UUID> removedRowIds = new HashSet<>(rowIdsAfterV86);
        removedRowIds.removeAll(rowIdsAfterV87);
        // fresh 3 + preexisting 的 update/delete 2；preexisting 已有 read 未被 V86 重复插入
        assertThat(removedRowIds).hasSize(5);

        // 3. 归档表完整记录被删数据，且可通过归档表精确回滚
        try (Connection c = open(); Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery(
                    "SELECT kind, count(*) FROM acl_v87_revoked_archive GROUP BY kind ORDER BY kind")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("acl_policies");
                assertThat(rs.getInt(2)).isEqualTo(6);
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("acl_row_policy");
                assertThat(rs.getInt(2)).isEqualTo(5);
                assertThat(rs.next()).isFalse();
            }

            // 模拟回滚：从归档表恢复
            st.execute("""
                    INSERT INTO acl_policies (id, role_id, type, subject, action, config, tenant_id,
                                              created_at, data_scope_type, data_scope_config)
                    SELECT (payload->>'id')::uuid, (payload->>'role_id')::uuid, payload->>'type',
                           payload->>'subject', payload->>'action', (payload->>'config')::jsonb,
                           payload->>'tenant_id', (payload->>'created_at')::timestamptz,
                           payload->>'data_scope_type',
                           CASE WHEN payload->>'data_scope_config' IS NULL THEN NULL
                                ELSE (payload->>'data_scope_config')::jsonb END
                      FROM acl_v87_revoked_archive WHERE kind = 'acl_policies'
                    ON CONFLICT (id) DO NOTHING
                    """);
            st.execute("""
                    INSERT INTO acl_row_policy (id, tenant_id, collection, principal_type, principal_id,
                                                action, expression, priority, enabled, description,
                                                created_at, updated_at)
                    SELECT (payload->>'id')::uuid, payload->>'tenant_id', payload->>'collection',
                           payload->>'principal_type', payload->>'principal_id', payload->>'action',
                           (payload->>'expression')::jsonb, (payload->>'priority')::int,
                           (payload->>'enabled')::boolean, payload->>'description',
                           (payload->>'created_at')::timestamptz, (payload->>'updated_at')::timestamptz
                      FROM acl_v87_revoked_archive WHERE kind = 'acl_row_policy'
                    ON CONFLICT (id) DO NOTHING
                    """);
        }
        assertThat(idsOf("SELECT id FROM acl_policies")).isEqualTo(actionIdsAfterV86);
        assertThat(idsOf("SELECT id FROM acl_row_policy")).isEqualTo(rowIdsAfterV86);
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    private Set<UUID> idsOf(String sql) throws Exception {
        Set<UUID> ids = new HashSet<>();
        try (Connection c = open(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                ids.add(rs.getObject(1, UUID.class));
            }
        }
        return ids;
    }
}
