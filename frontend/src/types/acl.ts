// 权限 / 用户 / 角色类型定义

export interface UserMeta {
  id: string;
  username: string;
  display_name: string;
  tenant_id: string;
  enabled: boolean;
  created_at: string;
}

export interface RoleMeta {
  id: string;
  name: string;
  description: string;
  /** US-308: 父角色 ID（角色继承）；null = 顶层角色 */
  parent_role_id?: string | null;
  tenant_id: string;
  created_at: string;
}

export type AclType = 'FIELD' | 'ROW' | 'ACTION';
export type AclAction = 'CREATE' | 'READ' | 'UPDATE' | 'DELETE';

export interface AclPolicy {
  id: string;
  role_id: string;
  type: AclType;
  subject: string;
  action: AclAction | null;
  config_json: string;
  data_scope_type?: 'ALL' | 'SELF' | 'DEPT' | string;
  tenant_id: string;
  created_at: string;
}

export interface EffectivePermissions {
  user_id: string;
  roles: RoleMeta[];
  policies_summary: Array<{ role_id: string; role_name: string }>;
}
