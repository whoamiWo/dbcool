import { Fragment, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { ErrorState } from '@/components/ErrorState';
import { EmptyState } from '@/components/EmptyState';
import { PermissionPreview } from '@/components/PermissionPreview';
import apiClient from '@/api/client';
import type { UserMeta, RoleMeta } from '@/types/acl';

interface ExtendedUser extends UserMeta {
  manager_id?: string | null;
  manager_name?: string | null;
  must_change_password?: boolean;
  roles?: { id: string; name: string; description?: string }[];
}

interface UserEditState {
  managerId: string;
  resetPwd: string;
  msg: string | null;
}

export function UsersListPage() {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const [showCreate, setShowCreate] = useState(false);
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [createManagerId, setCreateManagerId] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [expandedUserId, setExpandedUserId] = useState<string | null>(null);
  const [editState, setEditState] = useState<Record<string, UserEditState>>({});

  const { data, isLoading, isError, error: queryError, refetch } = useQuery({
    queryKey: ['admin', 'users'],
    queryFn: async () => {
      const r = await apiClient.get<{ code: number; data: UserMeta[] }>('/admin/users');
      if (Array.isArray(r)) return r as ExtendedUser[];
      return (r.data ?? []) as ExtendedUser[];
    },
  });

  const { data: rolesData } = useQuery({
    queryKey: ['admin', 'roles'],
    queryFn: async () => {
      const r = await apiClient.get<{ data?: RoleMeta[] } | RoleMeta[]>('/admin/roles');
      return Array.isArray(r) ? r : (r?.data ?? []);
    },
  });
  const roles = rolesData ?? [];

  const invalidateUsers = () => {
    qc.invalidateQueries({ queryKey: ['admin', 'users'] });
  };

  const createMutation = useMutation({
    mutationFn: async () => {
      const created = await apiClient.post<{ data?: { id?: string }; id?: string }>('/admin/users', {
        username, password, displayName: displayName || username,
      });
      const newId = (created as { data?: { id?: string } })?.data?.id || (created as { id?: string })?.id;
      if (newId && createManagerId) {
        await apiClient.patch(`/admin/users/${newId}`, { managerId: createManagerId });
      }
      return newId;
    },
    onSuccess: () => {
      invalidateUsers();
      setShowCreate(false);
      setUsername(''); setPassword(''); setDisplayName(''); setCreateManagerId('');
      setNotice('员工账号已创建。首次登录时系统将引导其修改初始密码。');
      setError(null);
    },
    onError: (err: unknown) => {
      const e = err as { response?: { data?: { message?: string } } };
      setError(e.response?.data?.message ?? t('usersList.createFailed'));
    },
  });

  const toggleEnabledMutation = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      apiClient.patch<UserMeta>(`/admin/users/${id}`, { enabled }),
    onSuccess: invalidateUsers,
  });

  const patchEditState = (uid: string, patch: Partial<UserEditState>) => {
    setEditState(prev => {
      const prevItem = prev[uid];
      const base: UserEditState = {
        managerId: prevItem?.managerId ?? '',
        resetPwd: prevItem?.resetPwd ?? '',
        msg: prevItem?.msg ?? null,
        ...patch,
      };
      return { ...prev, [uid]: base };
    });
  };

  const saveManager = async (u: ExtendedUser) => {
    const st = editState[u.id];
    try {
      await apiClient.patch(`/admin/users/${u.id}`, { managerId: st?.managerId || u.manager_id || null });
      patchEditState(u.id, { msg: '直属上级已保存（直属上级审批立即生效）' });
      invalidateUsers();
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } } };
      patchEditState(u.id, { msg: err?.response?.data?.message || '保存失败' });
    }
  };

  const toggleRole = async (u: ExtendedUser, role: RoleMeta, assign: boolean) => {
    try {
      if (assign) await apiClient.post(`/admin/users/${u.id}/roles/${role.id}`, {});
      else await apiClient.delete(`/admin/users/${u.id}/roles/${role.id}`);
      invalidateUsers();
      patchEditState(u.id, { msg: `已${assign ? '分配' : '移除'}角色「${role.name}」` });
    } catch {
      patchEditState(u.id, { msg: '角色变更失败' });
    }
  };

  const resetUserPwd = async (u: ExtendedUser) => {
    const pwd = editState[u.id]?.resetPwd ?? '';
    try {
      await apiClient.post(`/admin/users/${u.id}/password`, { password: pwd });
      patchEditState(u.id, { resetPwd: '', msg: '密码已重置。该员工下次登录将被要求修改新密码。' });
      invalidateUsers();
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } } };
      patchEditState(u.id, { msg: err?.response?.data?.message || '重置失败：密码至少 8 位且包含字母和数字' });
    }
  };

  if (isError) {
    return (
      <div>
        <h1>{t('usersList.pageTitle')}</h1>
        <ErrorState
          message={t('usersList.loadFailed', { error: (queryError as Error)?.message ?? '' })}
          onRetry={() => void refetch()}
        />
      </div>
    );
  }

  if (isLoading) return <p>{t('usersList.loading')}</p>;
  const users = data as ExtendedUser[] ?? [];

  const inpSt: React.CSSProperties = {
    padding: '8px 11px', width: '100%', boxSizing: 'border-box', borderRadius: 8,
    border: '1px solid var(--color-border-medium)', fontSize: 13.5, background: '#fff', color: '#1e293b',
  };

  return (
    <div style={{ maxWidth: 1180, margin: '0 auto' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', flexWrap: 'wrap', gap: 12, marginBottom: 18 }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 21, fontWeight: 700 }}>{t('usersList.pageTitleWithCount', { count: users.length })}</h1>
          <p style={{ margin: '5px 0 0', fontSize: 13, color: 'var(--color-text-muted)' }}>
            为员工配置直属上级（用于上级审批）、角色权限与登录密码管理。
          </p>
        </div>
        <button
          onClick={() => setShowCreate(!showCreate)}
          style={{ padding: '9px 18px', background: showCreate ? '#f1f5f9' : '#2563eb', color: showCreate ? '#334155' : '#ffffff', border: 'none', borderRadius: 8, cursor: 'pointer', fontWeight: 600, fontSize: 13.5 }}
        >
          {showCreate ? t('usersList.cancel') : '+ ' + t('usersList.newUserBtn')}
        </button>
      </div>

      {(error || notice) && (
        <div style={{ padding: '10px 14px', marginBottom: 14, borderRadius: 8, fontSize: 13, background: error ? '#fef2f2' : '#ecfdf5', color: error ? '#dc2626' : '#059669' }}>
          {error || notice}
        </div>
      )}

      {showCreate && (
        <div style={{ padding: 20, background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, marginBottom: 16 }}>
          <h3 style={{ margin: '0 0 14px', fontSize: 15 }}>新建员工账号</h3>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14 }}>
            <div>
              <label htmlFor="u-lbl-1" style={{ display: 'block', fontSize: 12.5, marginBottom: 5, color: '#475569' }}>{t('usersList.usernameLabel')} *</label>
              <input id="u-lbl-1" value={username} onChange={(e) => setUsername(e.target.value)} style={inpSt} placeholder="如 zhangsan" />
            </div>
            <div>
              <label htmlFor="u-lbl-2" style={{ display: 'block', fontSize: 12.5, marginBottom: 5, color: '#475569' }}>{t('usersList.passwordLabel')} *</label>
              <input id="u-lbl-2" type="password" value={password} onChange={(e) => setPassword(e.target.value)} style={inpSt} placeholder="至少8位，含字母和数字" />
            </div>
            <div>
              <label htmlFor="u-lbl-3" style={{ display: 'block', fontSize: 12.5, marginBottom: 5, color: '#475569' }}>{t('usersList.displayNameLabel')}</label>
              <input id="u-lbl-3" value={displayName} onChange={(e) => setDisplayName(e.target.value)} style={inpSt} placeholder="真实姓名" />
            </div>
            <div>
              <label style={{ display: 'block', fontSize: 12.5, marginBottom: 5, color: '#475569' }}>直属上级（可选）</label>
              <select value={createManagerId} onChange={(e) => setCreateManagerId(e.target.value)} style={inpSt}>
                <option value="">暂不设置</option>
                {users.map(u => <option key={u.id} value={u.id}>{u.display_name || u.username}</option>)}
              </select>
            </div>
          </div>
          <div style={{ fontSize: 12, color: '#64748b', marginTop: 10 }}>提示：新员工首次登录会被要求修改初始密码；创建后默认拥有普通成员（user）角色。</div>
          <div style={{ marginTop: 14 }}>
            <button
              onClick={() => createMutation.mutate()}
              disabled={!username || !password || createMutation.isPending}
              style={{ padding: '9px 22px', background: '#2563eb', color: '#ffffff', border: 'none', borderRadius: 8, cursor: 'pointer', fontWeight: 600 }}
            >
              {createMutation.isPending ? t('usersList.creating') : t('usersList.createBtn')}
            </button>
          </div>
        </div>
      )}

      {users.length === 0 && (
        <EmptyState
          title={t('usersList.emptyTitle')}
          description={t('usersList.emptyDesc')}
          actionLabel={t('usersList.emptyAction')}
          onAction={() => setShowCreate(true)}
        />
      )}

      <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13.5 }}>
          <thead>
            <tr style={{ background: '#f8fafc' }}>
              <th style={{ padding: '12px 14px', textAlign: 'left', color: '#475569' }}>{t('usersList.colUsername')}</th>
              <th style={{ padding: '12px 14px', textAlign: 'left', color: '#475569' }}>{t('usersList.colDisplayName')}</th>
              <th style={{ padding: '12px 14px', textAlign: 'left', color: '#475569' }}>角色 / 直属上级</th>
              <th style={{ padding: '12px 14px', textAlign: 'left', color: '#475569' }}>{t('usersList.colStatus')}</th>
              <th style={{ padding: '12px 14px', textAlign: 'right', color: '#475569' }}>{t('usersList.colAction')}</th>
            </tr>
          </thead>
          <tbody>
            {users.map((u) => {
              const st = editState[u.id] || { managerId: u.manager_id || '', resetPwd: '', msg: null };
              return (
                <Fragment key={u.id}>
                  <tr style={{ borderTop: '1px solid var(--color-border-light)' }}>
                    <td style={{ padding: '12px 14px', fontWeight: 500, color: '#1e293b' }}>
                      {u.username}
                      {u.must_change_password && <span style={{ marginLeft: 6, fontSize: 11, color: '#d97706' }}>(待改初始密码)</span>}
                    </td>
                    <td style={{ padding: '12px 14px' }}>{u.display_name}</td>
                    <td style={{ padding: '12px 14px' }}>
                      <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap', marginBottom: 3 }}>
                        {(u.roles && u.roles.length > 0 ? u.roles.map(r => r.name) : ['user']).map(rn => (
                          <span key={rn} style={{ fontSize: 11, padding: '1px 7px', borderRadius: 4, background: rn === 'admin' ? '#eff6ff' : '#f1f5f9', color: rn === 'admin' ? '#1d4ed8' : '#475569' }}>{rn}</span>
                        ))}
                      </div>
                      <div style={{ fontSize: 11.5, color: '#64748b' }}>上级：{u.manager_name || '未设置'}</div>
                    </td>
                    <td style={{ padding: '12px 14px' }}>
                      {u.enabled ? (
                        <span style={{ padding: '3px 9px', background: '#ecfdf5', color: '#059669', borderRadius: 10, fontSize: 12 }}>{t('usersList.statusEnabled')}</span>
                      ) : (
                        <span style={{ padding: '3px 9px', background: '#fef2f2', color: '#dc2626', borderRadius: 10, fontSize: 12 }}>{t('usersList.statusDisabled')}</span>
                      )}
                    </td>
                    <td style={{ padding: '12px 14px', textAlign: 'right', whiteSpace: 'nowrap' }}>
                      <button
                        onClick={() => {
                          if (expandedUserId !== u.id) patchEditState(u.id, { managerId: u.manager_id || '' });
                          setExpandedUserId(expandedUserId === u.id ? null : u.id);
                        }}
                        aria-expanded={expandedUserId === u.id}
                        style={{ padding: '5px 11px', marginRight: 6, background: '#eff6ff', color: '#1d4ed8', border: '1px solid #bfdbfe', borderRadius: 6, cursor: 'pointer', fontSize: 12.5 }}
                      >
                        {t('usersList.viewPermissions')}
                      </button>
                      <button
                        onClick={() => toggleEnabledMutation.mutate({ id: u.id, enabled: !u.enabled })}
                        style={{ padding: '5px 11px', background: u.enabled ? '#ffffff' : '#059669', color: u.enabled ? '#dc2626' : '#ffffff', border: u.enabled ? '1px solid #fecaca' : 'none', borderRadius: 6, cursor: 'pointer', fontSize: 12.5 }}
                      >
                        {u.enabled ? t('usersList.toggleDisable') : t('usersList.toggleEnable')}
                      </button>
                    </td>
                  </tr>
                  {expandedUserId === u.id && (
                    <tr style={{ background: '#f8fafc' }} aria-label={`${u.username} 权限与账号设置`}>
                      <td colSpan={5} style={{ padding: '16px 18px' }}>
                        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(280px, 1fr))', gap: 18 }}>
                          <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 10, padding: 14 }}>
                            <div style={{ fontSize: 13.5, fontWeight: 600, marginBottom: 8 }}>直属上级与角色分配</div>
                            <label style={{ fontSize: 12, color: '#64748b', display: 'block', marginBottom: 4 }}>直属上级（上级审批的审批人）</label>
                            <div style={{ display: 'flex', gap: 8 }}>
                              <select
                                aria-label="直属上级"
                                value={st.managerId}
                                onChange={e => patchEditState(u.id, { managerId: e.target.value })}
                                style={{ ...inpSt, flex: 1 }}
                              >
                                <option value="">未设置</option>
                                {users.filter(x => x.id !== u.id).map(x => <option key={x.id} value={x.id}>{x.display_name || x.username} ({x.username})</option>)}
                              </select>
                              <button onClick={() => saveManager(u)} style={{ padding: '7px 13px', borderRadius: 8, border: 'none', background: '#2563eb', color: '#fff', fontSize: 12.5, cursor: 'pointer' }}>保存</button>
                            </div>
                            <div style={{ marginTop: 12 }}>
                              <div style={{ fontSize: 12, color: '#64748b', marginBottom: 5 }}>分配角色</div>
                              <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
                                {roles.map(r => {
                                  const has = (u.roles || []).some(ur => ur.id === r.id || ur.name === r.name);
                                  return (
                                    <label key={r.id} style={{ fontSize: 12.5, display: 'inline-flex', alignItems: 'center', gap: 4, cursor: 'pointer' }}>
                                      <input type="checkbox" checked={has} onChange={e => toggleRole(u, r, e.target.checked)} />
                                      {r.name}
                                    </label>
                                  );
                                })}
                              </div>
                            </div>
                          </div>

                          <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 10, padding: 14 }}>
                            <div style={{ fontSize: 13.5, fontWeight: 600, marginBottom: 8 }}>重置登录密码</div>
                            <p style={{ fontSize: 11.5, color: '#64748b', margin: '0 0 8px' }}>重置后该员工所有已登录会话立即失效，下次登录强制修改新密码。</p>
                            <div style={{ display: 'flex', gap: 8 }}>
                              <input
                                type="password"
                                placeholder="新初始密码（≥8位字母+数字）"
                                value={st.resetPwd}
                                onChange={e => patchEditState(u.id, { resetPwd: e.target.value })}
                                style={{ ...inpSt, flex: 1 }}
                              />
                              <button onClick={() => resetUserPwd(u)} disabled={!st.resetPwd} style={{ padding: '7px 13px', borderRadius: 8, border: '1px solid #bfdbfe', background: '#eff6ff', color: '#1d4ed8', fontSize: 12.5, cursor: 'pointer' }}>重置</button>
                            </div>
                            {st.msg && <div style={{ marginTop: 10, fontSize: 12, color: '#059669' }}>{st.msg}</div>}
                            <div style={{ marginTop: 12, fontSize: 12, color: '#64748b' }}>{t('usersList.viewPermissions')}：</div>
                            <div style={{ maxHeight: 180, overflow: 'auto' }}><PermissionPreview userId={u.id} /></div>
                          </div>
                        </div>
                      </td>
                    </tr>
                  )}
                </Fragment>
              );
            })}
          </tbody>
        </table>
      </div>
    </div>
  );
}
