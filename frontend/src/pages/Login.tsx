import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { z } from 'zod';
import i18n from '@/i18n';
import { useIsMobile } from '@/hooks/useIsMobile';
import apiClient from '@/api/client';
import { useAuthStore } from '@/stores/auth';
import { useTranslation } from 'react-i18next';

const REMEMBER_KEY = 'nocobase:login:lastUsername';

const loginSchema = z.object({
  username: z.string().min(1, i18n.t('login.usernameRequired')),
  password: z.string().min(1, i18n.t('login.passwordRequired')),
});

type LoginForm = z.infer<typeof loginSchema>;

export function LoginPage() {
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [remember, setRemember] = useState(true);
  const [successHint, setSuccessHint] = useState<string | null>(null);
  const [oidcLoginPath, setOidcLoginPath] = useState<string | null>(null);
  const navigate = useNavigate();
  const setAuth = useAuthStore((s) => s.setAuth);
  const { t } = useTranslation();
  const isMobile = useIsMobile();

  const {
    register,
    handleSubmit,
    setValue,
    formState: { errors },
  } = useForm<LoginForm>({
    resolver: zodResolver(loginSchema),
    defaultValues: {
      username: localStorage.getItem(REMEMBER_KEY) ?? '',
      password: '',
    },
  });

  useEffect(() => {
    const last = localStorage.getItem(REMEMBER_KEY);
    if (last) setValue('username', last);
  }, [setValue]);

  useEffect(() => {
    let cancelled = false;
    Promise.resolve(apiClient.get('/auth/oidc/config'))
      .then((res: any) => {
        if (cancelled) return;
        // apiClient 响应拦截器已解出响应信封（{code, message, data}），此处不可再取 res.data
        const body = res?.code !== undefined ? res : (res?.data ?? res);
        if (body?.code === 0 && body?.data?.enabled) {
          setOidcLoginPath(body.data.loginPath || '/oauth2/authorization/nocobase-oidc');
        }
      })
      .catch(() => {
        // OIDC 未启用或后端未就绪时静默隐藏 SSO 入口，不影响账密登录
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const onSubmit = async (data: LoginForm) => {
    setLoading(true);
    setError(null);
    setSuccessHint(null);
    try {
      const res = await apiClient.post<{
        code: number;
        message: string;
        data: {
          access_token: string;
          refresh_token: string;
          user: { id: string; username: string; tenant_id: string; roles: string[] };
        };
      }>('/auth/login', data);

      if ((res as any).code !== 0) {
        setError((res as any).message);
        return;
      }

      // 记住用户名(US-501)
      if (remember) {
        localStorage.setItem(REMEMBER_KEY, data.username);
      } else {
        localStorage.removeItem(REMEMBER_KEY);
      }

      const respData = (res as any).data ?? (res as any);
      setAuth(
        respData.access_token ?? respData.accessToken ?? '',
        respData.refresh_token ?? respData.refreshToken ?? '',
        respData.user ?? respData,
      );
      if ((respData.user ?? respData)?.must_change_password) {
        navigate('/change-password', { replace: true });
        return;
      }
      setSuccessHint(i18n.t('login.successHint'));
      setTimeout(() => navigate('/home'), 300);
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } } };
      setError(err.response?.data?.message ?? i18n.t('login.error'));
    } finally {
      setLoading(false);
    }
  };

  return (
    <div
      style={{
        display: 'flex',
        justifyContent: 'center',
        alignItems: 'center',
        minHeight: '100vh',
        background: 'var(--color-bg-primary)',
      }}
    >
      <form
        onSubmit={handleSubmit(onSubmit)}
        style={{
          padding: isMobile ? 20 : 32,
          background: '#ffffff',
          borderRadius: 16,
          boxShadow: '0 16px 48px rgba(15, 23, 42, 0.08)',
          width: isMobile ? '100%' : 400,
          maxWidth: '100%',
          border: '1px solid var(--color-border-light)',
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginBottom: 16 }}>
          <div style={{ width: 42, height: 42, borderRadius: 11, background: 'linear-gradient(135deg, #2563eb, #3b82f6)', display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#fff', fontWeight: 700, fontSize: 20 }}>D</div>
          <div>
            <h1 style={{ margin: 0, fontSize: 24, color: '#0f172a', fontWeight: 700, letterSpacing: '-0.02em' }}>{t('app.title')}</h1>
            <p style={{ color: 'var(--color-text-muted)', margin: '4px 0 0', fontSize: 13 }}>{t('login.subtitle')}</p>
          </div>
        </div>

        {error && (
          <div
            role="alert"
            style={{
              padding: '8px 12px',
              marginBottom: 12,
              background: '#fef2f2',
              color: '#dc2626',
              borderRadius: 6,
              borderLeft: '4px solid var(--color-error)',
              fontSize: 13,
              display: 'flex',
              justifyContent: 'space-between',
              alignItems: 'center',
            }}
          >
            <span>❌ {error}</span>
            <button type="button" onClick={() => setError(null)}
                    style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--color-error)', fontSize: 14 }}>
              ✕
            </button>
          </div>
        )}

        {successHint && (
          <div style={{ padding: 8, marginBottom: 12, background: 'rgba(16,185,129,0.2)',
                        color: 'var(--color-success)', borderRadius: 4, borderLeft: '4px solid var(--color-success)', fontSize: 13 }}>
            ✅ {successHint}
          </div>
        )}

        <div style={{ marginBottom: 12 }}>
          <label style={{ display: 'block', marginBottom: 4, color: 'var(--color-text-secondary)' }}>{t('login.username')}</label>
          <input
            {...register('username')}
            autoComplete="username"
            style={{ width: '100%', padding: isMobile ? 12 : 8, minHeight: isMobile ? 44 : undefined, fontSize: isMobile ? 16 : 14, background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border-light)', borderRadius: 'var(--radius-sm)', color: 'var(--color-text-primary)' }}
          />
          {errors.username && (
            <span style={{ color: 'var(--color-error)', fontSize: 12 }}>{errors.username.message}</span>
          )}
        </div>

        <div style={{ marginBottom: 16 }}>
          <label style={{ display: 'block', marginBottom: 4, color: 'var(--color-text-secondary)' }}>{t('login.password')}</label>
          <input
            {...register('password')}
            type="password"
            autoComplete="current-password"
            style={{ width: '100%', padding: isMobile ? 12 : 8, minHeight: isMobile ? 44 : undefined, fontSize: isMobile ? 16 : 14, background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border-light)', borderRadius: 'var(--radius-sm)', color: 'var(--color-text-primary)' }}
          />
          {errors.password && (
            <span style={{ color: 'var(--color-error)', fontSize: 12 }}>{errors.password.message}</span>
          )}
        </div>

        {/* US-501: 记住用户名 + 忘记密码占位 */}
        <div style={{ display: 'flex', justifyContent: 'space-between',
                      alignItems: 'center', marginBottom: 16, fontSize: 13 }}>
          <label style={{ display: 'flex', alignItems: 'center', cursor: 'pointer',
                          color: 'var(--color-text-muted)' }}>
            <input type="checkbox" checked={remember}
                   onChange={(e) => setRemember(e.target.checked)}
                   style={{ marginRight: 6 }} />
            {t('login.remember')}
          </label>
          <button
            type="button"
            onClick={() => alert(t('login.resetHint'))}
            style={{ color: 'var(--color-primary-400)', textDecoration: 'none', fontSize: 13, background: 'none', border: 'none', padding: 0, cursor: 'pointer' }}
          >
            {t('login.forgot')}
          </button>
        </div>

        <button
          type="submit"
          disabled={loading}
          style={{
            width: '100%',
            padding: 10,
            background: loading ? 'var(--color-text-disabled)' : 'var(--color-primary-500)',
            color: loading ? '#ffffff' : '#ffffff',
            border: 'none',
            borderRadius: 4,
            cursor: loading ? 'not-allowed' : 'pointer',
            fontSize: 14,
          }}
        >
          {loading ? t('login.loading') : t('login.submit')}
        </button>

        {/* W8: 钉钉扫码登录入口（跳转到 /auth/dingtalk） */}
        <button
          type="button"
          onClick={() => navigate('/auth/dingtalk')}
          style={{
            width: '100%',
            padding: 10,
            marginTop: 12,
            background: 'transparent',
            color: 'var(--color-text-secondary)',
            border: '1px solid var(--color-border-light)',
            borderRadius: 4,
            cursor: 'pointer',
            fontSize: 14,
          }}
        >
          {t('login.dingtalk')}
        </button>

        {oidcLoginPath && (
          <button
            type="button"
            data-testid="oidc-sso-button"
            onClick={() => { window.location.href = oidcLoginPath; }}
            style={{
              width: '100%',
              padding: 10,
              marginTop: 12,
              background: 'transparent',
              color: 'var(--color-primary-600, #2563eb)',
              border: '1px solid var(--color-primary-300, #93c5fd)',
              borderRadius: 4,
              cursor: 'pointer',
              fontSize: 14,
              fontWeight: 500,
            }}
          >
            企业统一身份认证 (OIDC / SSO)
          </button>
        )}

        <p style={{ fontSize: 12, color: 'var(--color-text-muted)', marginTop: 16, textAlign: 'center' }}>
          {t('login.scaffoldHint')}
        </p>
      </form>
    </div>
  );
}
