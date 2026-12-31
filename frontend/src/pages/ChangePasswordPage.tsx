import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { KeyRound, ShieldCheck, LogOut } from 'lucide-react';
import apiClient from '@/api/client';
import { useAuthStore } from '@/stores/auth';

export function ChangePasswordPage() {
  const navigate = useNavigate();
  const { user, clear, mustChangePassword, setMustChangePassword, setAuth } = useAuthStore();
  const [oldPassword, setOldPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const strength = (() => {
    if (!newPassword) return { label: '', color: '#cbd5e1', width: 0 };
    const score = (newPassword.length >= 8 ? 1 : 0) + (/[A-Z]/.test(newPassword) ? 1 : 0)
      + (/[0-9]/.test(newPassword) ? 1 : 0) + (/[^A-Za-z0-9]/.test(newPassword) ? 1 : 0);
    if (score <= 1) return { label: '弱', color: '#dc2626', width: 33 };
    if (score <= 2) return { label: '中', color: '#d97706', width: 66 };
    return { label: '强', color: '#059669', width: 100 };
  })();

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    if (newPassword.length < 8 || !/[A-Za-z]/.test(newPassword) || !/[0-9]/.test(newPassword)) {
      setError('新密码至少 8 位，且必须同时包含字母和数字');
      return;
    }
    if (newPassword !== confirmPassword) {
      setError('两次输入的新密码不一致');
      return;
    }
    setSubmitting(true);
    try {
      const res = await apiClient.post<unknown>('/auth/password', { oldPassword, newPassword });
      const body = res as { data?: unknown } | undefined;
      const outer = (body && typeof body === 'object' && 'data' in body ? body.data : body) as { data?: unknown } | undefined;
      const inner = (outer && typeof outer === 'object' && 'data' in outer ? outer.data : outer) as { access_token?: string; refresh_token?: string } | undefined;
      const fresh = inner ?? {};
      setMustChangePassword(false);
      if (user && fresh?.access_token) {
        setAuth(fresh.access_token, fresh.refresh_token || useAuthStore.getState().refreshToken || '', user);
      }
      navigate('/home', { replace: true });
    } catch (err) {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message
        ?? (err as Error)?.message ?? '修改失败，请检查原密码是否正确';
      setError(msg);
    } finally {
      setSubmitting(false);
    }
  };

  const inputSt: React.CSSProperties = {
    width: '100%', padding: '11px 13px', borderRadius: 8, border: '1px solid var(--color-border-medium)',
    fontSize: 14, boxSizing: 'border-box', outline: 'none', color: '#1e293b', background: '#fff',
  };

  return (
    <div style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center', background: '#f3f5f9', padding: 16 }}>
      <form
        onSubmit={submit}
        style={{ width: 440, maxWidth: '100%', background: '#ffffff', borderRadius: 16, padding: '32px 32px 28px', border: '1px solid rgba(15,23,42,0.08)', boxShadow: '0 16px 48px rgba(15,23,42,0.08)' }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginBottom: 18 }}>
          <div style={{ width: 44, height: 44, borderRadius: 12, background: '#eff6ff', color: '#2563eb', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
            <KeyRound size={22} />
          </div>
          <div>
            <h1 style={{ margin: 0, fontSize: 20, fontWeight: 700, color: '#0f172a' }}>
              {mustChangePassword ? '请修改初始密码' : '修改登录密码'}
            </h1>
            <p style={{ margin: '4px 0 0', fontSize: 13, color: '#64748b' }}>账号：{user?.username}</p>
          </div>
        </div>

        {mustChangePassword && (
          <div style={{ display: 'flex', gap: 8, padding: '11px 14px', borderRadius: 8, background: '#fffbeb', border: '1px solid #fde68a', color: '#92400e', fontSize: 13, lineHeight: 1.55, marginBottom: 18 }}>
            <ShieldCheck size={18} style={{ flexShrink: 0, marginTop: 1 }} />
            <span>为保障企业数据安全，首次登录或密码被管理员重置后，必须先设置新密码才能继续使用系统。</span>
          </div>
        )}

        {error && (
          <div role="alert" style={{ background: '#fef2f2', color: '#dc2626', padding: '10px 12px', borderRadius: 8, fontSize: 13, marginBottom: 14 }}>
            {error}
          </div>
        )}

        <label style={{ display: 'block', fontSize: 13, fontWeight: 500, color: '#475569', marginBottom: 6 }}>当前密码</label>
        <input type="password" autoComplete="current-password" required value={oldPassword} onChange={e => setOldPassword(e.target.value)} style={{ ...inputSt, marginBottom: 14 }} placeholder="输入当前使用的密码" />

        <label style={{ display: 'block', fontSize: 13, fontWeight: 500, color: '#475569', marginBottom: 6 }}>新密码（至少 8 位，包含字母和数字）</label>
        <input type="password" autoComplete="new-password" required value={newPassword} onChange={e => setNewPassword(e.target.value)} style={inputSt} placeholder="输入新密码" />
        {newPassword && (
          <div style={{ margin: '8px 0 14px' }}>
            <div style={{ height: 5, borderRadius: 3, background: '#e2e8f0', overflow: 'hidden' }}>
              <div style={{ height: '100%', width: `${strength.width}%`, background: strength.color, transition: 'all .2s' }} />
            </div>
            <div style={{ fontSize: 11.5, color: strength.color, marginTop: 4 }}>密码强度：{strength.label}</div>
          </div>
        )}

        <label style={{ display: 'block', fontSize: 13, fontWeight: 500, color: '#475569', marginBottom: 6, marginTop: newPassword ? 0 : 14 }}>确认新密码</label>
        <input type="password" autoComplete="new-password" required value={confirmPassword} onChange={e => setConfirmPassword(e.target.value)} style={{ ...inputSt, marginBottom: 22 }} placeholder="再次输入新密码" />

        <button
          type="submit"
          disabled={submitting}
          style={{ width: '100%', padding: '11px 16px', borderRadius: 8, border: 'none', background: '#2563eb', color: '#ffffff', fontSize: 14.5, fontWeight: 600, cursor: submitting ? 'not-allowed' : 'pointer', opacity: submitting ? 0.7 : 1 }}
        >
          {submitting ? '正在提交…' : '确认修改并进入工作台'}
        </button>

        <button
          type="button"
          onClick={() => { clear(); navigate('/login'); }}
          style={{ marginTop: 12, width: '100%', padding: '8px', border: 'none', background: 'transparent', color: '#64748b', fontSize: 13, cursor: 'pointer', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 5 }}
        >
          <LogOut size={14} /> 退出登录，换个账号
        </button>
      </form>
    </div>
  );
}
