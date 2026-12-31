-- V86：企业可用性基线（密码安全、审批业务绑定、普通角色开箱权限）

-- 1. 账号安全：强制改密、密码修改时间、登录失败锁定
ALTER TABLE users ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE users ADD COLUMN IF NOT EXISTS password_changed_at TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN IF NOT EXISTS failed_login_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ;

-- 2. 审批模板与业务集合绑定（如请假模板绑定 leave_requests 的 status 字段）
ALTER TABLE approval_template ADD COLUMN IF NOT EXISTS bind_collection VARCHAR(64);
ALTER TABLE approval_template ADD COLUMN IF NOT EXISTS status_field VARCHAR(64);
ALTER TABLE approval_template ADD COLUMN IF NOT EXISTS fields_json JSONB;
ALTER TABLE approval_template ADD COLUMN IF NOT EXISTS approval_kind VARCHAR(32);

-- 3. 审批实例记录关联的业务记录（回写状态与跳转用）
ALTER TABLE approval_request ADD COLUMN IF NOT EXISTS biz_collection VARCHAR(64);
ALTER TABLE approval_request ADD COLUMN IF NOT EXISTS biz_record_id VARCHAR(64);

-- 4. 存量 admin 若仍为初始口令 admin123，强制首次登录改密
UPDATE users
   SET must_change_password = TRUE
 WHERE username = 'admin'
   AND password_hash = '$2b$10$ZFPOnWhoeHlttyF88mVEDuOiIHMsfS7tH1WpWk1J2B03thOFCkzxS';

-- 5. 为普通角色 user 补种已有集合的 ACTION 权限（动作层允许，行级范围由 acl_row_policy 控制）
INSERT INTO acl_policies (id, role_id, type, subject, action, config, data_scope_type, tenant_id, created_at)
SELECT gen_random_uuid(), r.id, 'ACTION', c.name, a.act, '{}'::jsonb, 'ALL', c.tenant_id, now()
  FROM collection_meta c
  JOIN roles r ON r.tenant_id = c.tenant_id AND r.name = 'user'
 CROSS JOIN (VALUES ('READ'), ('CREATE'), ('UPDATE'), ('DELETE')) AS a(act)
 WHERE NOT EXISTS (
     SELECT 1 FROM acl_policies p
      WHERE p.role_id = r.id AND p.tenant_id = c.tenant_id
        AND p.type = 'ACTION' AND p.subject = c.name AND p.action = a.act
 );

-- 6. 普通角色行级策略：全部可读；只能修改/删除本人创建的记录（不覆盖已有策略）
INSERT INTO acl_row_policy (id, tenant_id, collection, principal_type, principal_id, action, expression, priority, enabled, description, created_at, updated_at)
SELECT gen_random_uuid(), c.tenant_id, c.name, 'role', 'user', 'read',
       '{"field":"id","op":"not_null"}'::jsonb, 0, TRUE, '默认：普通成员可查看业务数据', now(), now()
  FROM collection_meta c
 WHERE EXISTS (SELECT 1 FROM roles r WHERE r.tenant_id = c.tenant_id AND r.name = 'user')
   AND NOT EXISTS (
     SELECT 1 FROM acl_row_policy p
      WHERE p.tenant_id = c.tenant_id AND p.collection = c.name AND p.action = 'read'
 );

INSERT INTO acl_row_policy (id, tenant_id, collection, principal_type, principal_id, action, expression, priority, enabled, description, created_at, updated_at)
SELECT gen_random_uuid(), c.tenant_id, c.name, 'role', 'user', 'update',
       '{"field":"created_by","op":"eq","value":"$currentUser"}'::jsonb, 0, TRUE, '默认：仅可修改本人创建的记录', now(), now()
  FROM collection_meta c
 WHERE EXISTS (SELECT 1 FROM roles r WHERE r.tenant_id = c.tenant_id AND r.name = 'user')
   AND NOT EXISTS (
     SELECT 1 FROM acl_row_policy p
      WHERE p.tenant_id = c.tenant_id AND p.collection = c.name AND p.action = 'update'
 );

INSERT INTO acl_row_policy (id, tenant_id, collection, principal_type, principal_id, action, expression, priority, enabled, description, created_at, updated_at)
SELECT gen_random_uuid(), c.tenant_id, c.name, 'role', 'user', 'delete',
       '{"field":"created_by","op":"eq","value":"$currentUser"}'::jsonb, 0, TRUE, '默认：仅可删除本人创建的记录', now(), now()
  FROM collection_meta c
 WHERE EXISTS (SELECT 1 FROM roles r WHERE r.tenant_id = c.tenant_id AND r.name = 'user')
   AND NOT EXISTS (
     SELECT 1 FROM acl_row_policy p
      WHERE p.tenant_id = c.tenant_id AND p.collection = c.name AND p.action = 'delete'
 );
