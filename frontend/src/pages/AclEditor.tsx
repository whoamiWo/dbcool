import { useState } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useSearchParams } from 'react-router-dom';
import apiClient from '@/api/client';
import type { AclAction, AclPolicy, AclType, RoleMeta } from '@/types/acl';

interface CollectionItem {
  name: string;
  title?: string;
}

type DataScope = 'ALL' | 'SELF' | 'DEPT';

function unwrapList<T>(r: T[] | { data?: T[] } | undefined): T[] {
  if (Array.isArray(r)) return r;
  return r?.data ?? [];
}

/**
 * ACL 权限编辑器(US-303/304/305 统一).
 *
 * 只暴露后端真实强制执行的配置项：
 * - ACTION：控制角色能否对某表执行 CREATE/READ/UPDATE/DELETE（AclEnforcer.isAllowed）
 * - FIELD：按 action 隐藏字段（action=READ 隐藏读取字段；CREATE/UPDATE 禁止写入，AclEnforcer）
 * - data_scope_type：数据范围（ALL 全部 / SELF 仅本人创建 / DEPT 本部门及下级，AclEnforcer）
 *
 * 说明：单条表达式过滤行（如 dept = sales）由「行级权限」/admin/row-acl（acl_row_policy 表）负责；
 * acl_policies 的 type=ROW 不被后端读取，故本页不再提供会误导管理员的假 ROW 选项。
 */
export function AclEditorPage() {
  const qc = useQueryClient();
  const [params] = useSearchParams();
  const roleId = params.get('roleId');
  const [subject, setSubject] = useState('customer');
  const [newType, setNewType] = useState<AclType>('ACTION');
  const [newAction, setNewAction] = useState<AclAction>('READ');
  const [dataScope, setDataScope] = useState<DataScope>('ALL');
  const [hiddenFields, setHiddenFields] = useState('ssn');
  const [error, setError] = useState<string | null>(null);

  const { data: rolesRaw } = useQuery({
    queryKey: ['admin', 'roles'],
    queryFn: () => apiClient.get<RoleMeta[] | { data?: RoleMeta[] }>('/admin/roles'),
  });
  const roles = rolesRaw !== undefined ? unwrapList(rolesRaw) : undefined;

  const { data: policiesRaw } = useQuery({
    queryKey: ['admin', 'acl', roleId],
    queryFn: () => apiClient.get<AclPolicy[] | { data?: AclPolicy[] }>(`/admin/acl?roleId=${roleId}`),
    enabled: !!roleId,
  });

  const { data: collectionsRaw } = useQuery({
    queryKey: ['collections'],
    queryFn: () => apiClient.get<CollectionItem[] | { data?: CollectionItem[] }>('/collections'),
  });
  const collections = unwrapList(collectionsRaw);

  const createMutation = useMutation({
    mutationFn: () => {
      let config = '{}';
      let action: AclAction | null = newAction;
      if (newType === 'FIELD') {
        const hidden = hiddenFields.split(',').map((s) => s.trim()).filter(Boolean);
        config = JSON.stringify({ hidden, readonly: [] });
      }
      return apiClient.post<AclPolicy>('/admin/acl', {
        roleId,
        type: newType,
        subject: subject.trim() || 'customer',
        action,
        config,
        data_scope_type: dataScope,
      });
    },
    onSuccess: () => {
      setError(null);
      qc.invalidateQueries({ queryKey: ['admin', 'acl', roleId] });
    },
    onError: (err: unknown) => {
      const e = err as { response?: { data?: { message?: string } } };
      setError(e.response?.data?.message ?? '创建失败');
    },
  });

  const deleteMutation = useMutation({
    mutationFn: (id: string) => apiClient.delete(`/admin/acl/${id}`),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['admin', 'acl', roleId] }),
  });

  if (!roleId) {
    return (
      <div>
        <h1>🔐 ACL 权限配置</h1>
        <p>请先到 <a href="/admin/roles">角色管理</a> 选择一个角色。</p>
      </div>
    );
  }

  const role = roles?.find((r) => r.id === roleId);
  const ps = unwrapList(policiesRaw);
  // 当前 subject 不在列表（如默认 customer 或已下线表）时仍保留可选项，避免 select 值丢失
  const subjectOptions = collections.some((c) => c.name === subject)
    ? collections
    : [{ name: subject || 'customer', title: subject || 'customer' }, ...collections];

  return (
    <div>
      <h1>🔐 权限配置 — 角色 {role?.name ?? roleId}</h1>
      {error && (
        <div style={{ padding: 8, marginBottom: 12, background: 'rgba(239,68,68,0.2)', color: 'var(--color-error)', borderRadius: 4 }}>
          {error}
        </div>
      )}

      <div style={{ padding: 16, background: 'var(--color-surface)', borderRadius: 8, marginBottom: 16, boxShadow: '0 1px 3px rgba(0,0,0,0.1)' }}>
        <h3 style={{ marginTop: 0 }}>+ 添加策略</h3>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(4, 1fr)', gap: 8, marginBottom: 8 }}>
          <select aria-label="授权对象" value={subject} onChange={(e) => setSubject(e.target.value)} style={{ padding: 6 }}>
            {subjectOptions.map((c) => (
              <option key={c.name} value={c.name}>
                {c.name}{c.title && c.title !== c.name ? ` — ${c.title}` : ''}
              </option>
            ))}
          </select>
          <select aria-label="策略类型" value={newType} onChange={(e) => setNewType(e.target.value as AclType)} style={{ padding: 6 }}>
            <option value="ACTION">操作权限 (ACTION)</option>
            <option value="FIELD">字段权限 (FIELD)</option>
          </select>
          {newType === 'FIELD' ? (
            <input aria-label="隐藏字段" value={hiddenFields} onChange={(e) => setHiddenFields(e.target.value)} placeholder="ssn, password" style={{ padding: 6 }} />
          ) : (
            <select aria-label="操作动作" value={newAction} onChange={(e) => setNewAction(e.target.value as AclAction)} style={{ padding: 6 }}>
              <option value="READ">READ</option>
              <option value="CREATE">CREATE</option>
              <option value="UPDATE">UPDATE</option>
              <option value="DELETE">DELETE</option>
            </select>
          )}
          <select aria-label="数据范围" value={dataScope} onChange={(e) => setDataScope(e.target.value as DataScope)} style={{ padding: 6 }}>
            <option value="ALL">数据范围：全部 (ALL)</option>
            <option value="SELF">数据范围：仅本人创建 (SELF)</option>
            <option value="DEPT">数据范围：本部门及下级 (DEPT)</option>
          </select>
        </div>
        <button
          onClick={() => createMutation.mutate()}
          disabled={createMutation.isPending}
          style={{ padding: '8px 16px', background: 'var(--color-success)', color: '#ffffff', border: 'none', borderRadius: 4, cursor: 'pointer' }}
        >
          添加
        </button>
      </div>

      <h3>现有策略({ps.length})</h3>
      {ps.length === 0 ? (
        <p style={{ color: 'var(--color-text-muted)' }}>暂无策略</p>
      ) : (
        <table style={{ width: '100%', borderCollapse: 'collapse', background: 'var(--color-surface)', borderRadius: 8, overflow: 'hidden' }}>
          <thead>
            <tr style={{ background: 'var(--color-bg-secondary)' }}>
              <th style={{ padding: 8, textAlign: 'left' }}>类型</th>
              <th style={{ padding: 8, textAlign: 'left' }}>对象</th>
              <th style={{ padding: 8, textAlign: 'left' }}>Action</th>
              <th style={{ padding: 8, textAlign: 'left' }}>数据范围</th>
              <th style={{ padding: 8, textAlign: 'left' }}>配置</th>
              <th style={{ padding: 8, textAlign: 'right' }} aria-label="操作"></th>
            </tr>
          </thead>
          <tbody>
            {ps.map((p) => (
              <tr key={p.id} style={{ borderTop: '1px solid var(--color-border-light)' }}>
                <td style={{ padding: 8 }}>
                  <span style={{ padding: '2px 8px', background: typeColor(p.type), color: 'var(--color-text-primary)', borderRadius: 4, fontSize: 11 }}>
                    {p.type}
                  </span>
                </td>
                <td style={{ padding: 8, fontFamily: 'monospace' }}>{p.subject}</td>
                <td style={{ padding: 8 }}>{p.action ?? '—'}</td>
                <td style={{ padding: 8 }}>{p.data_scope_type ?? 'ALL'}</td>
                <td style={{ padding: 8, fontSize: 12, fontFamily: 'monospace', color: 'var(--color-text-disabled)' }}>{p.config_json}</td>
                <td style={{ padding: 8, textAlign: 'right' }}>
                  <button
                    onClick={() => deleteMutation.mutate(p.id)}
                    style={{ padding: '2px 8px', background: 'var(--color-error)', color: '#ffffff', border: 'none', borderRadius: 4, fontSize: 12, cursor: 'pointer' }}
                  >
                    删
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <p style={{ fontSize: 12, color: 'var(--color-text-disabled)', marginTop: 16 }}>
        💡 提示：
        ① 新模型默认只给 <code>admin</code> 角色配 4 个操作权限，普通角色须在此显式授予 ACTION 权限后才能访问对应表；
        ② 字段权限的「隐藏字段」在 <code>action=READ</code> 时对读取结果生效，<code>action=CREATE/UPDATE</code> 时禁止写入这些字段；
        ③ 需要按条件过滤行（如 <code>dept = sales</code>）请到 <a href="/admin/row-acl">行级权限</a> 配置。
        注意：表上一旦配置了行级策略，未命中任何策略的角色（含 admin）默认不可见，请同时为管理员配置一条兜底可见策略。
      </p>
    </div>
  );
}

function typeColor(t: AclType): string {
  return { FIELD: 'var(--color-secondary-500)', ROW: 'var(--color-info)', ACTION: 'var(--color-error)' }[t] ?? 'var(--color-text-disabled)';
}
