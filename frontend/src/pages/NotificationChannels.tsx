import React, { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';

type ChannelType = 'EMAIL' | 'WEBHOOK' | 'DINGTALK' | 'WECHAT_WORK';

interface Channel {
  id: string;
  type: ChannelType;
  name: string;
  config: Record<string, unknown>;
  events: string;
  enabled: boolean;
  description: string;
  created_at: string;
  updated_at: string;
}

interface TypeSchema {
  type: ChannelType;
  label: string;
  config_schema: Record<string, unknown>;
}

const TYPE_COLORS: Record<ChannelType, string> = {
  EMAIL: 'var(--color-info)',
  WEBHOOK: 'var(--color-success)',
  DINGTALK: 'var(--color-info)',
  WECHAT_WORK: 'var(--color-success)',
};

export function NotificationChannelsPage() {
  const { t } = useTranslation();
  const nav = useNavigate();
  const [channels, setChannels] = useState<Channel[]>([]);
  const [types, setTypes] = useState<TypeSchema[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<Partial<Channel> | null>(null);
  const [testResult, setTestResult] = useState<{ ok: boolean; detail: string } | null>(null);

  const token = localStorage.getItem('nocobase_access_token') || '';
  const authHeaders = { Authorization: `Bearer ${token}` };

  async function loadChannels() {
    setLoading(true); setError(null);
    try {
      const r = await fetch('/api/admin/notification-channels', { headers: authHeaders });
      if (r.status === 401) { nav('/login'); return; }
      const d = await r.json();
      setChannels(d.data || []);
    } catch (e: any) { setError(e.message); }
    finally { setLoading(false); }
  }

  async function loadTypes() {
    try {
      const r = await fetch('/api/admin/notification-channels/types', { headers: authHeaders });
      if (r.ok) setTypes((await r.json()).data || []);
    } catch { /* ignore */ }
  }

  /* eslint-disable react-hooks/set-state-in-effect, react-hooks/exhaustive-deps -- 安全：loadTypes/loadChannels 为异步回调，setState 在 promise resolve 后调用；空依赖仅在挂载时拉取一次 */
  useEffect(() => { loadTypes(); loadChannels(); }, []);
  /* eslint-enable react-hooks/set-state-in-effect, react-hooks/exhaustive-deps */

  async function save() {
    if (!editing) return;
    const method = editing.id ? 'PUT' : 'POST';
    const url = editing.id
      ? `/api/admin/notification-channels/${editing.id}`
      : '/api/admin/notification-channels';
    try {
      const r = await fetch(url, {
        method,
        headers: { ...authHeaders, 'Content-Type': 'application/json' },
        body: JSON.stringify(editing),
      });
      if (!r.ok) { setError(await r.text()); return; }
      setEditing(null);
      await loadChannels();
    } catch (e: any) { setError(e.message); }
  }

  async function remove(id: string) {
    if (!confirm(t('notificationChannels.confirmDelete'))) return;
    await fetch(`/api/admin/notification-channels/${id}`, { method: 'DELETE', headers: authHeaders });
    loadChannels();
  }

  async function toggle(c: Channel) {
    await fetch(`/api/admin/notification-channels/${c.id}`, {
      method: 'PUT',
      headers: { ...authHeaders, 'Content-Type': 'application/json' },
      body: JSON.stringify({ ...c, enabled: !c.enabled }),
    });
    loadChannels();
  }

  async function testChannel(c: Channel) {
    setTestResult(null);
    const recipient = prompt(t('notificationChannels.testRecipientPrompt'), '');
    if (recipient === null) return;
    try {
      const r = await fetch(`/api/admin/notification-channels/${c.id}/test`, {
        method: 'POST',
        headers: { ...authHeaders, 'Content-Type': 'application/json' },
        body: JSON.stringify({
          title: t('notificationChannels.testNotificationTitle', { type: c.type }),
          body: t('notificationChannels.testNotificationBody'),
          recipient,
        }),
      });
      const d = await r.json();
      setTestResult({ ok: !!d.data?.success, detail: d.data?.detail || d.message || 'unknown' });
    } catch (e: any) { setTestResult({ ok: false, detail: e.message }); }
  }

  function configString(c: Channel) {
    const entries = Object.entries(c.config || {});
    if (entries.length === 0) return <span style={{ color: 'var(--color-text-muted)' }}>{t('notificationChannels.noConfig')}</span>;
    return entries.slice(0, 3).map(([k, v]) => (
      <div key={k} style={{ fontSize: 12, color: 'var(--color-bg-secondary)' }}>
        <code style={{ color: 'var(--color-text-muted)' }}>{k}</code> = <code>{String(v).slice(0, 40)}{String(v).length > 40 ? '…' : ''}</code>
      </div>
    ));
  }

  return (
    <div style={{ padding: 24, maxWidth: 1200 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 16 }}>
        <h2 style={{ margin: 0 }}>{t('notificationChannels.pageTitle')}</h2>
        <button
          onClick={() => setEditing({
            type: 'WEBHOOK',
            name: '',
            config: { url: '', method: 'POST', timeout_seconds: 5 },
            events: '',
            enabled: true,
            description: '',
          })}
          style={{ background: 'var(--color-info)', color: 'var(--color-text-primary)', border: 'none', padding: '8px 16px', borderRadius: 6, cursor: 'pointer' }}
        >{t('notificationChannels.newChannel')}</button>
      </div>

      <div style={{ marginBottom: 12, color: 'var(--color-text-muted)', fontSize: 13 }}>
        {t('notificationChannels.descHint')}
        <br />
        {t('notificationChannels.emptyEventsHint')}
      </div>

      <div style={{ marginBottom: 16, display: 'flex', gap: 12, alignItems: 'center' }}>
        <span style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>{loading ? t('notificationChannels.loading') : t('notificationChannels.countItems', { count: channels.length })}</span>
        {error && <span style={{ color: 'var(--color-error)', fontSize: 13 }}>{error}</span>}
        {testResult && (
          <span style={{
            color: testResult.ok ? 'var(--color-success)' : 'var(--color-error)',
            fontSize: 13,
            background: testResult.ok ? 'rgba(var(--color-success-rgb, 16,185,129),0.2)' : 'var(--color-error)',
            padding: '4px 10px', borderRadius: 4,
          }}>
            {testResult.ok ? '✓' : '✗'} {testResult.detail}
          </span>
        )}
      </div>

      <table style={{ width: '100%', borderCollapse: 'collapse', background: 'var(--color-text-primary)', boxShadow: '0 1px 3px var(--color-bg-primary)' }}>
        <thead style={{ background: 'var(--color-bg-tertiary)' }}>
          <tr>
            <th style={th}>{t('notificationChannels.colType')}</th>
            <th style={th}>{t('notificationChannels.colName')}</th>
            <th style={th}>{t('notificationChannels.colConfig')}</th>
            <th style={th}>{t('notificationChannels.colEvents')}</th>
            <th style={th}>{t('notificationChannels.colEnabled')}</th>
            <th style={th}>{t('notificationChannels.colDesc')}</th>
            <th style={th}>{t('notificationChannels.colAction')}</th>
          </tr>
        </thead>
        <tbody>
          {channels.map((c) => (
            <tr key={c.id} style={{ borderTop: '1px solid var(--color-border-medium)' }}>
              <td style={td}>
                <span style={{
                  background: TYPE_COLORS[c.type] || 'var(--color-text-muted)',
                  color: 'var(--color-text-primary)', padding: '2px 8px',
                  borderRadius: 10, fontSize: 12, fontWeight: 600,
                }}>{c.type}</span>
              </td>
              <td style={td}><strong>{c.name}</strong></td>
              <td style={td}>{configString(c)}</td>
              <td style={td}><code style={{ fontSize: 12, color: 'var(--color-text-muted)' }}>{c.events || t('notificationChannels.allEvents')}</code></td>
              <td style={td}>
                <button
                  onClick={() => toggle(c)}
                  style={{
                    background: c.enabled ? 'var(--color-success)' : 'var(--color-text-muted)',
                    color: 'var(--color-text-primary)', border: 'none', borderRadius: 12,
                    padding: '2px 10px', cursor: 'pointer', fontSize: 12,
                  }}
                >{c.enabled ? t('notificationChannels.enabled') : t('notificationChannels.disabled')}</button>
              </td>
              <td style={{ ...td, maxWidth: 200, color: 'var(--color-text-muted)', fontSize: 13 }}>{c.description}</td>
              <td style={td}>
                <button onClick={() => testChannel(c)} style={btnTest}>{t('notificationChannels.testBtn')}</button>
                <button onClick={() => setEditing(c)} style={btnEdit}>{t('notificationChannels.editBtn')}</button>
                <button onClick={() => remove(c.id)} style={btnDelete}>{t('notificationChannels.deleteBtn')}</button>
              </td>
            </tr>
          ))}
          {!loading && channels.length === 0 && (
            <tr>
              <td colSpan={7} style={{ ...td, textAlign: 'center', color: 'var(--color-text-muted)', padding: 24 }}>
                <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 8 }}>
                  <span>{t('notificationChannels.emptyHint')}</span>
                  <button
                    aria-label={t('notificationChannels.emptyCreateAria')}
                    onClick={() => setEditing({
                      type: 'WEBHOOK',
                      name: '',
                      config: { url: '', method: 'POST', timeout_seconds: 5 },
                      events: '',
                      enabled: true,
                      description: '',
                    })}
                    style={{
                      padding: '6px 14px',
                      background: 'var(--color-accent, #2563eb)',
                      color: '#fff',
                      border: 'none',
                      borderRadius: 4,
                      cursor: 'pointer',
                    }}
                  >
                    {t('notificationChannels.newChannel')}
                  </button>
                </div>
              </td>
            </tr>
          )}
        </tbody>
      </table>

      {editing && (
        <div role="presentation" style={modalOverlay} onClick={() => setEditing(null)}>
          <div role="presentation" style={modalCard} onClick={(e) => e.stopPropagation()}>
            <h3>{editing.id ? t('notificationChannels.editModalEdit') : t('notificationChannels.editModalNew')}</h3>

            <Field label={t('notificationChannels.fieldType')}>
              <select
                value={editing.type}
                onChange={(e) => {
                  const nextType = e.target.value as ChannelType;
                  const schema = types.find((s) => s.type === nextType);
                  setEditing({ ...editing, type: nextType, config: schema ? { ...schema.config_schema } : {} });
                }}
                style={input}
              >
                {types.map((tp) => <option key={tp.type} value={tp.type}>{tp.label}({tp.type})</option>)}
              </select>
            </Field>

            <Field label={t('notificationChannels.fieldName')}>
              <input value={editing.name || ''} onChange={(e) => setEditing({ ...editing, name: e.target.value })} style={input} />
            </Field>

            {editing.type === 'EMAIL' && (
              <div style={{ padding: 8, background: 'var(--color-bg-tertiary)', borderRadius: 4, marginTop: 8 }}>
                <strong style={{ fontSize: 12 }}>{t('notificationChannels.smtpConfig')}</strong>
                {[
                  { k: 'host', label: t('notificationChannels.smtpHost') },
                  { k: 'port', label: t('notificationChannels.smtpPort'), type: 'number' as const },
                  { k: 'username', label: t('notificationChannels.smtpUsername') },
                  { k: 'password', label: t('notificationChannels.smtpPassword'), type: 'password' as const },
                  { k: 'encryption', label: t('notificationChannels.smtpEncryption'), type: 'select' as const, options: ['none', 'starttls', 'ssl'] },
                  { k: 'from', label: t('notificationChannels.smtpFrom') },
                ].map(({ k, label, type, options }) => (
                  <div key={k} style={{ display: 'flex', alignItems: 'center', gap: 8, marginTop: 4 }}>
                    <span style={{ fontSize: 11, width: 64, color: 'var(--color-text-disabled)' }}>{label}</span>
                    {type === 'select' ? (
                      <select
                        value={(editing.config?.[k] as string) ?? ''}
                        onChange={(e) => setEditing({ ...editing, config: { ...editing.config, [k]: e.target.value } })}
                        style={input}
                      >
                        {options.map((o) => <option key={o} value={o}>{o}</option>)}
                      </select>
                    ) : (
                      <input
                        type={type}
                        value={(editing.config?.[k] as string) ?? ''}
                        onChange={(e) => setEditing({ ...editing, config: { ...editing.config, [k]: e.target.value } })}
                        style={input}
                      />
                    )}
                  </div>
                ))}
              </div>
            )}
            <Field label={t('notificationChannels.configJsonField', { type: editing.type })}>
              <textarea
                value={JSON.stringify(editing.config || {}, null, 2)}
                onChange={(e) => {
                  try { setEditing({ ...editing, config: JSON.parse(e.target.value) }); }
                  catch { /* ignore parse error mid-typing */ }
                }}
                style={{ ...input, height: 140, fontFamily: 'monospace', fontSize: 12 }}
              />
            </Field>

            <Field label={t('notificationChannels.eventsField')}>
              <input
                value={editing.events || ''}
                onChange={(e) => setEditing({ ...editing, events: e.target.value })}
                placeholder={t('notificationChannels.eventsPlaceholder')}
                style={input}
              />
            </Field>

            <Field label={t('notificationChannels.enabledField')}>
              <input type="checkbox" checked={editing.enabled ?? true} onChange={(e) => setEditing({ ...editing, enabled: e.target.checked })} />
            </Field>

            <Field label={t('notificationChannels.descField')}>
              <input value={editing.description || ''} onChange={(e) => setEditing({ ...editing, description: e.target.value })} style={input} />
            </Field>

            <div style={{ marginTop: 16, display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
              <button onClick={() => setEditing(null)} style={btnCancel}>{t('notificationChannels.cancelBtn')}</button>
              <button onClick={save} style={btnSave}>{t('notificationChannels.saveBtn')}</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function Field({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <label style={{ display: 'block', marginBottom: 12 }}>
      <div style={{ fontSize: 12, color: 'var(--color-text-muted)', marginBottom: 4 }}>{label}</div>
      {children}
    </label>
  );
}

const th: React.CSSProperties = { padding: '8px 12px', textAlign: 'left', fontSize: 13, fontWeight: 600 };
const td: React.CSSProperties = { padding: '8px 12px', fontSize: 13, verticalAlign: 'top' };
const input: React.CSSProperties = { width: '100%', padding: '6px 10px', border: '1px solid var(--color-border-medium)', borderRadius: 4 };
const btnTest: React.CSSProperties = { background: 'var(--color-info)', border: 'none', padding: '4px 10px', borderRadius: 4, cursor: 'pointer', marginRight: 4 };
const btnEdit: React.CSSProperties = { background: 'var(--color-primary-500)', border: 'none', padding: '4px 10px', borderRadius: 4, cursor: 'pointer', marginRight: 4 };
const btnDelete: React.CSSProperties = { background: 'var(--color-error)', border: 'none', padding: '4px 10px', borderRadius: 4, cursor: 'pointer' };
const btnCancel: React.CSSProperties = { background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border-medium)', padding: '6px 14px', borderRadius: 4, cursor: 'pointer' };
const btnSave: React.CSSProperties = { background: 'var(--color-info)', color: 'var(--color-text-primary)', border: 'none', padding: '6px 14px', borderRadius: 4, cursor: 'pointer' };
const modalOverlay: React.CSSProperties = { position: 'fixed', inset: 0, background: 'var(--color-bg-primary)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 100 };
const modalCard: React.CSSProperties = { background: 'var(--color-text-primary)', padding: 24, borderRadius: 8, width: 600, maxHeight: '90vh', overflow: 'auto' };
