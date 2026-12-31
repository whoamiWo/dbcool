-- V87：撤销 V86 为普通角色 user 批量播种的默认 ACTION/行级权限
--
-- 背景：V86 原版本第 5、6 段在部署时自动给所有租户的 user 角色授予全部存量集合的
-- READ/CREATE/UPDATE/DELETE ACTION 权限及默认行策略；V86 已部署执行后不可原地改写
-- （否则 Flyway checksum 校验失败）。本迁移撤销 V86 本次实际写入的记录。
--
-- 精确归属判据（避免误删管理员在 V86 之前已有的同名权限）：
-- 1. 归属角色为当前租户 name='user' 的角色；
-- 2. 记录特征与 V86 插入语句完全一致：
--    - ACTION：type='ACTION'、action IN ('READ','CREATE','UPDATE','DELETE')、
--      config='{}'::jsonb、data_scope_type='ALL'、data_scope_config IS NULL；
--    - 行策略：principal_type='role'、principal_id='user'、priority=0、enabled=TRUE、
--      description 为 V86 固定文案、expression 为 V86 固定表达式；
--    注：刻意【不】要求 subject/collection 当前仍存在于 collection_meta。V86 只对当时存在的
--    集合播种，若 V86 后某集合被删除，其 ACL 会成为孤儿，但仍属于 V86 写入的放权，必须一并清理。
-- 3. created_at 落在 flyway_schema_history 中 version='86' 的执行窗口内
--    [installed_on, installed_on + (execution_time + 5000) ms]。
--    原理：同一迁移事务内 now() 为事务开始时间，V86 全部 INSERT 共用同一个 created_at，
--    落在该窗口内；V86 之前人工创建的行 created_at 早于 installed_on，不会被命中。
-- 4. 被删除的行先写入归档表 acl_v87_revoked_archive，可通过备份或归档表回滚。

CREATE TABLE IF NOT EXISTS acl_v87_revoked_archive (
    kind            VARCHAR(16) NOT NULL,
    source_id       UUID NOT NULL,
    payload         JSONB NOT NULL,
    revoked_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (kind, source_id)
);

INSERT INTO acl_v87_revoked_archive (kind, source_id, payload)
SELECT 'acl_policies', p.id, to_jsonb(p)
  FROM acl_policies p
  JOIN roles r ON r.id = p.role_id AND r.tenant_id = p.tenant_id AND r.name = 'user'
  JOIN flyway_schema_history h ON h.version = '86' AND h.success = TRUE
 WHERE p.type = 'ACTION'
   AND p.action IN ('READ', 'CREATE', 'UPDATE', 'DELETE')
   AND p.config = '{}'::jsonb
   AND p.data_scope_type = 'ALL'
   AND p.data_scope_config IS NULL
   AND p.created_at >= h.installed_on
   AND p.created_at <= h.installed_on + ((h.execution_time + 5000) * INTERVAL '1 millisecond')
ON CONFLICT (kind, source_id) DO NOTHING;

INSERT INTO acl_v87_revoked_archive (kind, source_id, payload)
SELECT 'acl_row_policy', p.id, to_jsonb(p)
  FROM acl_row_policy p
  JOIN flyway_schema_history h ON h.version = '86' AND h.success = TRUE
 WHERE p.principal_type = 'role'
   AND p.principal_id = 'user'
   AND p.priority = 0
   AND p.enabled = TRUE
   AND (
        (p.action = 'read'
         AND p.description = '默认：普通成员可查看业务数据'
         AND p.expression = '{"field":"id","op":"not_null"}'::jsonb)
     OR (p.action = 'update'
         AND p.description = '默认：仅可修改本人创建的记录'
         AND p.expression = '{"field":"created_by","op":"eq","value":"$currentUser"}'::jsonb)
     OR (p.action = 'delete'
         AND p.description = '默认：仅可删除本人创建的记录'
         AND p.expression = '{"field":"created_by","op":"eq","value":"$currentUser"}'::jsonb)
   )
   AND p.created_at >= h.installed_on
   AND p.created_at <= h.installed_on + ((h.execution_time + 5000) * INTERVAL '1 millisecond')
ON CONFLICT (kind, source_id) DO NOTHING;

DELETE FROM acl_policies p
 USING acl_v87_revoked_archive a
 WHERE a.kind = 'acl_policies'
   AND a.source_id = p.id;

DELETE FROM acl_row_policy p
 USING acl_v87_revoked_archive a
 WHERE a.kind = 'acl_row_policy'
   AND a.source_id = p.id;
