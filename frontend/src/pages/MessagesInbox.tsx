import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Bell, CheckCheck, Settings2, ChevronRight, Inbox, Clock } from 'lucide-react';
import apiClient from '@/api/client';

interface Message {
  id: string;
  type: string;
  title: string;
  body: string;
  related_id: string;
  deeplink?: string;
  priority?: string;
  digest_count?: number;
  read: boolean;
  read_at?: string;
  created_at: string;
}

interface InboxResp {
  unread_count: number;
  messages: Message[];
  limit: number;
  next_cursor: string;
  has_more: boolean;
}

/** 通知类型（E3）——与后端 NotifyDispatcher 常量一致 */
const TYPE_TABS: { key: string; label: string; color: string; bg: string }[] = [
  { key: '', label: '全部', color: '#475569', bg: '#f1f5f9' },
  { key: 'APPROVAL_TODO', label: '待审批', color: '#d97706', bg: '#fffbeb' },
  { key: 'APPROVAL_RESULT', label: '审批结果', color: '#059669', bg: '#ecfdf5' },
  { key: 'MENTION', label: '提到我', color: '#2563eb', bg: '#eff6ff' },
  { key: 'COMMENT', label: '评论', color: '#7c3aed', bg: '#f5f3ff' },
  { key: 'DUE_SOON', label: '即将到期', color: '#ea580c', bg: '#fff7ed' },
  { key: 'WORKFLOW_NOTICE', label: '流程通知', color: '#0891b2', bg: '#ecfeff' },
  { key: 'WORKFLOW_FAILED', label: '流程失败', color: '#dc2626', bg: '#fef2f2' },
  { key: 'QUOTA', label: '额度', color: '#475569', bg: '#f1f5f9' },
  { key: 'SYSTEM', label: '系统', color: '#475569', bg: '#f1f5f9' },
];

function typeMeta(type: string) {
  return TYPE_TABS.find(t => t.key && (t.key === type || t.label === type)) ?? { label: type || '消息', color: '#2563eb', bg: '#eff6ff' };
}

/**
 * 通知中心（E3）
 */
export function MessagesInboxPage() {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [type, setType] = useState('');
  const [stack, setStack] = useState<{ cursor: string | null; messages: Message[] }>({
    cursor: null,
    messages: [],
  });
  const [prefs, setPrefs] = useState<Record<string, any>>({});
  const [prefsMsg, setPrefsMsg] = useState<string | null>(null);
  const [prefsOpen, setPrefsOpen] = useState(false);

  useEffect(() => {
    apiClient
      .get<Record<string, any>>('/users/me/preferences')
      .then(r => setPrefs((r as any)?.data ?? r ?? {}))
      .catch(() => setPrefs({}));
  }, []);

  const notifyPrefs: Record<string, any> = prefs.notify ?? {};
  const isEnabled = (typeKey: string) => {
    const v = notifyPrefs[typeKey];
    if (v === undefined) return true;
    return Array.isArray(v) ? v.length > 0 : Boolean(v);
  };
  const togglePref = (typeKey: string) => {
    const nextNotify = {
      ...notifyPrefs,
      [typeKey]: isEnabled(typeKey) ? [] : ['EMAIL'],
    };
    setPrefs({ ...prefs, notify: nextNotify });
  };
  const setQuiet = (idx: 0 | 1, value: string) => {
    const current = Array.isArray(notifyPrefs.quietHours) ? notifyPrefs.quietHours : ['22:00', '08:00'];
    const next = [...current];
    next[idx] = value;
    setPrefs({ ...prefs, notify: { ...notifyPrefs, quietHours: next } });
  };
  const savePrefs = async () => {
    setPrefsMsg(null);
    try {
      const saved = await apiClient.put<Record<string, any>>('/users/me/preferences', prefs);
      setPrefs((saved as any)?.data ?? saved ?? prefs);
      setPrefsMsg('偏好已保存');
    } catch (e: any) {
      setPrefsMsg(e?.response?.data?.message ?? e?.message ?? '保存失败');
    }
  };

  const { data, isLoading } = useQuery({
    queryKey: ['messages', unreadOnly, type, stack.cursor],
    queryFn: () => {
      const p = new URLSearchParams();
      p.set('unreadOnly', String(unreadOnly));
      p.set('limit', '20');
      if (stack.cursor) p.set('before', stack.cursor);
      if (type) p.set('type', type);
      return apiClient.get<InboxResp>('/messages?' + p.toString());
    },
  });

  const merged: Message[] = [...stack.messages, ...(data?.messages ?? [])];

  const markRead = useMutation({
    mutationFn: (id: string) => apiClient.post(`/messages/${id}/read`),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['messages'] });
      qc.invalidateQueries({ queryKey: ['messages-unread'] });
    },
  });

  const markAll = useMutation({
    mutationFn: () => apiClient.post('/messages/read-all'),
    onSuccess: () => {
      setStack({ cursor: null, messages: [] });
      qc.invalidateQueries({ queryKey: ['messages'] });
      qc.invalidateQueries({ queryKey: ['messages-unread'] });
    },
  });

  const open = (m: Message) => {
    if (!m.read) markRead.mutate(m.id);
    if (m.deeplink) navigate(m.deeplink);
  };

  const loadMore = () => {
    if (!data?.next_cursor) return;
    setStack({ cursor: data.next_cursor, messages: merged });
  };

  const resetPaging = () => setStack({ cursor: null, messages: [] });

  return (
    <div style={{ maxWidth: 960, margin: '0 auto' }}>
      {/* 页头 */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', flexWrap: 'wrap', gap: 12, marginBottom: 20 }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 22, fontWeight: 700, color: 'var(--color-text-primary)', display: 'flex', alignItems: 'center', gap: 10 }}>
            <Bell size={22} color="#2563eb" /> 通知中心
          </h1>
          <p style={{ margin: '6px 0 0', fontSize: 13, color: 'var(--color-text-muted)' }}>
            集中查看审批结果、流程通知和协作消息，点击消息可直接跳转到对应业务。
          </p>
        </div>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
          <button
            type="button"
            onClick={() => setPrefsOpen(v => !v)}
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              padding: '7px 14px',
              borderRadius: 8,
              border: '1px solid var(--color-border-medium)',
              background: prefsOpen ? '#eff6ff' : '#ffffff',
              color: prefsOpen ? 'var(--color-primary-600)' : 'var(--color-text-secondary)',
              fontSize: 13,
              cursor: 'pointer',
            }}
          >
            <Settings2 size={15} /> 通知偏好
          </button>
          <button
            type="button"
            onClick={() => markAll.mutate()}
            disabled={markAll.isPending || (data?.unread_count ?? 0) === 0}
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              padding: '7px 14px',
              borderRadius: 8,
              border: '1px solid var(--color-border-medium)',
              background: '#ffffff',
              color: (data?.unread_count ?? 0) === 0 ? 'var(--color-text-disabled)' : 'var(--color-primary-600)',
              fontSize: 13,
              cursor: (data?.unread_count ?? 0) === 0 ? 'not-allowed' : 'pointer',
            }}
          >
            <CheckCheck size={15} /> 全部已读
          </button>
        </div>
      </div>

      {/* 筛选卡片 */}
      <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '12px 16px', marginBottom: 16 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            {TYPE_TABS.map(tab => {
              const active = type === tab.key;
              return (
                <button
                  key={tab.key || 'all'}
                  type="button"
                  onClick={() => { setType(tab.key); resetPaging(); }}
                  style={{
                    padding: '5px 12px',
                    borderRadius: 16,
                    fontSize: 12.5,
                    fontWeight: active ? 600 : 500,
                    border: active ? '1px solid rgba(37,99,235,0.3)' : '1px solid transparent',
                    background: active ? 'rgba(37,99,235,0.1)' : '#f8fafc',
                    color: active ? 'var(--color-primary-600)' : 'var(--color-text-secondary)',
                    cursor: 'pointer',
                    transition: 'all 120ms ease',
                  }}
                >
                  {tab.label}
                </button>
              );
            })}
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 12, fontSize: 13 }}>
            <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, color: 'var(--color-text-secondary)', cursor: 'pointer', fontSize: 13 }}>
              <input
                type="checkbox"
                checked={unreadOnly}
                onChange={(e) => { setUnreadOnly(e.target.checked); resetPaging(); }}
              />
              {t('messages.unreadOnly')}
            </label>
            <span style={{ color: 'var(--color-text-muted)', fontSize: 12 }}>
              {t('messages.unread')} <b style={{ color: 'var(--color-error)' }}>{data?.unread_count ?? 0}</b>
            </span>
          </div>
        </div>

        {prefsOpen && (
          <div style={{ marginTop: 14, paddingTop: 14, borderTop: '1px solid var(--color-border-light)' }}>
            <p style={{ margin: '0 0 12px', fontSize: 12, color: 'var(--color-text-muted)' }}>
              站外通知渠道开关：关闭后仍会在「通知中心」保留消息，仅不再推送邮件等外部渠道。
            </p>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(150px, 1fr))', gap: 8 }}>
              {TYPE_TABS.filter(tb => tb.key).map(tb => {
                const on = isEnabled(tb.key);
                return (
                  <button
                    key={tb.key}
                    type="button"
                    role="switch"
                    aria-checked={on}
                    aria-label={`${tb.label} 站外通知`}
                    onClick={() => togglePref(tb.key)}
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      padding: '7px 12px',
                      borderRadius: 8,
                      border: '1px solid var(--color-border-light)',
                      background: '#f8fafc',
                      fontSize: 13,
                      color: 'var(--color-text-primary)',
                      cursor: 'pointer',
                    }}
                  >
                    <span>{tb.label}</span>
                    <span
                      style={{
                        width: 28,
                        height: 16,
                        borderRadius: 8,
                        background: on ? 'var(--color-primary-500)' : '#cbd5e1',
                        position: 'relative',
                        display: 'inline-block',
                      }}
                    >
                      <span
                        style={{
                          width: 12,
                          height: 12,
                          borderRadius: '50%',
                          background: '#fff',
                          position: 'absolute',
                          top: 2,
                          left: on ? 14 : 2,
                        }}
                      />
                    </span>
                  </button>
                );
              })}
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginTop: 14, flexWrap: 'wrap', fontSize: 13, color: 'var(--color-text-secondary)' }}>
              <Clock size={14} /> 免打扰时段
              <input type="time" value={notifyPrefs.quietHours?.[0] ?? '22:00'} onChange={e => setQuiet(0, e.target.value)} style={{ padding: '4px 8px', border: '1px solid var(--color-border-medium)' }} />
              <span>至</span>
              <input type="time" value={notifyPrefs.quietHours?.[1] ?? '08:00'} onChange={e => setQuiet(1, e.target.value)} style={{ padding: '4px 8px', border: '1px solid var(--color-border-medium)' }} />
              <button
                type="button"
                onClick={savePrefs}
                style={{ marginLeft: 'auto', padding: '6px 16px', borderRadius: 6, border: 'none', background: 'var(--color-primary-500)', color: '#fff', fontSize: 13, cursor: 'pointer' }}
              >
                保存偏好
              </button>
              {prefsMsg && <span style={{ color: 'var(--color-success)', fontSize: 12 }}>{prefsMsg}</span>}
            </div>
          </div>
        )}
      </div>

      {/* 消息列表 */}
      {isLoading && stack.messages.length === 0 ? (
        <div style={{ background: '#ffffff', borderRadius: 12, padding: 40, textAlign: 'center', color: 'var(--color-text-muted)', border: '1px solid var(--color-border-light)' }}>
          {t('common.loading')}
        </div>
      ) : merged.length === 0 ? (
        <div
          style={{
            background: '#ffffff',
            borderRadius: 14,
            border: '1px solid var(--color-border-light)',
            padding: '52px 24px',
            textAlign: 'center',
          }}
        >
          <div style={{ width: 64, height: 64, borderRadius: '50%', background: '#eff6ff', color: '#60a5fa', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', marginBottom: 16 }}>
            <Inbox size={30} />
          </div>
          <h3 style={{ margin: '0 0 8px', fontSize: 16, fontWeight: 600, color: 'var(--color-text-primary)' }}>
            {unreadOnly ? '没有未读消息' : t('messages.emptyTitle')}
          </h3>
          <p style={{ margin: '0 auto 20px', maxWidth: 380, fontSize: 13, color: 'var(--color-text-muted)', lineHeight: 1.6 }}>
            {unreadOnly ? '所有消息都已查看完毕，可以切换到「全部」查看历史通知。' : t('messages.emptyDescription')}
          </p>
          <div style={{ display: 'flex', justifyContent: 'center', gap: 10, flexWrap: 'wrap' }}>
            {unreadOnly ? (
              <button
                type="button"
                onClick={() => { setUnreadOnly(false); resetPaging(); }}
                style={{ padding: '8px 18px', borderRadius: 8, border: '1px solid var(--color-border-medium)', background: '#fff', color: 'var(--color-text-primary)', fontSize: 13, cursor: 'pointer' }}
              >
                查看全部消息
              </button>
            ) : null}
            <button
              type="button"
              onClick={() => navigate('/approvals')}
              style={{ padding: '8px 18px', borderRadius: 8, border: 'none', background: 'var(--color-primary-500)', color: '#fff', fontSize: 13, cursor: 'pointer' }}
            >
              前往审批中心
            </button>
          </div>
        </div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          {merged.map((m) => {
            const meta = typeMeta(m.type);
            const isHigh = m.priority === 'HIGH';
            return (
              <div
                key={m.id}
                role="button"
                tabIndex={0}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' || e.key === ' ') {
                    e.preventDefault();
                    open(m);
                  }
                }}
                onClick={() => open(m)}
                style={{
                  display: 'flex',
                  alignItems: 'flex-start',
                  gap: 14,
                  padding: '16px 20px',
                  background: '#ffffff',
                  borderRadius: 12,
                  cursor: 'pointer',
                  border: m.read ? '1px solid var(--color-border-light)' : '1px solid rgba(37, 99, 235, 0.22)',
                  boxShadow: m.read ? 'none' : '0 2px 8px rgba(37, 99, 235, 0.05)',
                  transition: 'box-shadow 150ms ease, border-color 150ms ease',
                }}
                onMouseEnter={(e) => { e.currentTarget.style.borderColor = 'rgba(37,99,235,0.4)'; }}
                onMouseLeave={(e) => { e.currentTarget.style.borderColor = m.read ? 'var(--color-border-light)' : 'rgba(37,99,235,0.22)'; }}
              >
                <span
                  style={{
                    width: 40,
                    height: 40,
                    borderRadius: 10,
                    background: isHigh ? '#fef2f2' : meta.bg,
                    color: isHigh ? '#dc2626' : meta.color,
                    fontSize: 13,
                    fontWeight: 600,
                    display: 'inline-flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    flexShrink: 0,
                  }}
                >
                  {isHigh ? '紧急' : meta.label.slice(0, 2)}
                </span>

                <div style={{ flex: 1, minWidth: 0 }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
                      {!m.read && <span style={{ width: 7, height: 7, borderRadius: '50%', background: '#ef4444', flexShrink: 0 }} />}
                      <strong style={{ fontSize: 14.5, fontWeight: m.read ? 500 : 600, color: m.read ? 'var(--color-text-secondary)' : 'var(--color-text-primary)' }}>
                        {m.title}
                      </strong>
                      {(m.digest_count ?? 1) > 1 && (
                        <span style={{ fontSize: 11, color: '#dc2626', background: '#fef2f2', padding: '1px 6px', borderRadius: 4 }}>
                          ×{m.digest_count}
                        </span>
                      )}
                      {!m.read && (
                        <span style={{ fontSize: 11, fontWeight: 600, color: '#dc2626' }}>{t('messages.unreadLabel')}</span>
                      )}
                    </div>
                    <span style={{ fontSize: 12, color: 'var(--color-text-muted)', flexShrink: 0 }}>
                      {new Date(m.created_at).toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false })}
                    </span>
                  </div>

                  <div style={{ marginTop: 6, fontSize: 13, color: 'var(--color-text-secondary)', lineHeight: 1.6 }}>
                    {m.body}
                  </div>

                  <div style={{ marginTop: 8, display: 'flex', alignItems: 'center', gap: 10, fontSize: 11.5 }}>
                    <span style={{ padding: '2px 8px', borderRadius: 4, background: meta.bg, color: meta.color, fontWeight: 500 }}>
                      {meta.label}
                    </span>
                    {m.deeplink && (
                      <span style={{ color: 'var(--color-primary-500)', display: 'inline-flex', alignItems: 'center' }}>
                        查看详情 <ChevronRight size={13} />
                      </span>
                    )}
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}

      {data?.has_more && (
        <div style={{ marginTop: 16, textAlign: 'center' }}>
          <button
            type="button"
            onClick={loadMore}
            style={{ padding: '8px 24px', borderRadius: 8, border: '1px solid var(--color-border-medium)', background: '#fff', color: 'var(--color-text-primary)', fontSize: 13, cursor: 'pointer' }}
          >
            {t('messages.loadMore', { count: merged.length })}
          </button>
        </div>
      )}
    </div>
  );
}
