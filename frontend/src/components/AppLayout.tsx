import { Outlet, Link, useNavigate, useLocation } from 'react-router-dom';
import { useEffect, useRef, useState } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useQuery } from '@tanstack/react-query';
import {
  LayoutDashboard,
  Bell,
  CheckSquare,
  FolderKanban,
  BookOpen,
  MessageCircle,
  Users,
  Building2,
  Table2,
  Workflow,
  Bot,
  Database,
  Settings,
  ShieldCheck,
  FileText,
  ChevronDown,
  ChevronRight,
  Menu,
  PanelLeftClose,
  PanelLeftOpen,
  LogOut,
  User as UserIcon,
  Globe,
  KeyRound,
  Boxes,
  Languages,
  type LucideIcon,
} from 'lucide-react';
import { useAuthStore } from '@/stores/auth';
import { useIsMobile } from '@/hooks/useIsMobile';
import { disconnectStomp } from '@/lib/stompClient';
import { GlobalSearchPanel } from '@/components/GlobalSearchPanel';
import { NotificationBell } from '@/components/NotificationBell';
import { EmbeddedSdkProvider } from '@/components/EmbeddedSdkProvider';
import { useTranslation } from 'react-i18next';
import { changeLanguage } from '@/i18n';
import apiClient from '@/api/client';
import type { CollectionMeta } from '@/types/collection';

/** AppLayout 内部的 QueryClient（测试覆盖用） */
const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false, staleTime: Infinity } },
});

/** 移动端底部导航 */
const MOBILE_BOTTOM_NAV = [
  { path: '/home', label: '工作台', icon: LayoutDashboard },
  { path: '/approvals', label: '审批', icon: CheckSquare },
  { path: '/im', label: '消息', icon: MessageCircle },
  { path: '/wiki/kb', label: '知识库', icon: BookOpen },
  { path: '/profile', label: '我的', icon: UserIcon },
];

interface NavEntry {
  path: string;
  labelZh: string;
  labelEn: string;
  icon: LucideIcon;
  exact?: boolean;
}

const DAILY_NAV: NavEntry[] = [
  { path: '/home', labelZh: '工作台', labelEn: 'Workbench', icon: LayoutDashboard },
  { path: '/apps', labelZh: '业务应用', labelEn: 'Business Apps', icon: Table2 },
  { path: '/approvals', labelZh: '审批中心', labelEn: 'Approvals', icon: CheckSquare },
  { path: '/messages', labelZh: '通知中心', labelEn: 'Notifications', icon: Bell },
  { path: '/projects', labelZh: '项目协作', labelEn: 'Projects', icon: FolderKanban },
  { path: '/wiki/kb', labelZh: '知识库', labelEn: 'Knowledge Base', icon: BookOpen },
  { path: '/im', labelZh: '即时通讯', labelEn: 'Messages', icon: MessageCircle },
  { path: '/directory', labelZh: '通讯录', labelEn: 'Contacts', icon: Users },
];

const ADMIN_GROUPS: { titleZh: string; titleEn: string; items: NavEntry[] }[] = [
  {
    titleZh: '数据与表单',
    titleEn: 'Data & Forms',
    items: [
      { path: '/designer/schemas', labelZh: '数据模型', labelEn: 'Data Models', icon: Database },
      { path: '/designer/form-templates', labelZh: '表单模板', labelEn: 'Form Templates', icon: Table2 },
      { path: '/designer/views', labelZh: '视图管理', labelEn: 'Views', icon: LayoutDashboard },
      { path: '/admin/er', labelZh: 'ER 图', labelEn: 'ER Diagram', icon: Boxes },
    ],
  },
  {
    titleZh: '流程与智能',
    titleEn: 'Automation',
    items: [
      { path: '/designer/workflows', labelZh: '工作流设计', labelEn: 'Workflows', icon: Workflow },
      { path: '/designer/instances', labelZh: '流程实例', labelEn: 'Instances', icon: Workflow },
      { path: '/agent', labelZh: 'AI 助手', labelEn: 'AI Assistant', icon: Bot },
    ],
  },
  {
    titleZh: '组织与权限',
    titleEn: 'Org & Access',
    items: [
      { path: '/admin/users', labelZh: '用户管理', labelEn: 'Users', icon: Users },
      { path: '/admin/org', labelZh: '组织结构', labelEn: 'Organization', icon: Building2 },
      { path: '/admin/roles', labelZh: '角色管理', labelEn: 'Roles', icon: ShieldCheck },
      { path: '/admin/acl', labelZh: '权限配置', labelEn: 'Permissions', icon: ShieldCheck },
      { path: '/admin/row-acl', labelZh: '行级权限', labelEn: 'Row-level ACL', icon: ShieldCheck },
    ],
  },
  {
    titleZh: '系统运维',
    titleEn: 'System',
    items: [
      { path: '/admin/audit', labelZh: '审计日志', labelEn: 'Audit Logs', icon: FileText },
      { path: '/admin/notifications', labelZh: '通知渠道', labelEn: 'Notify Channels', icon: Settings },
      { path: '/admin/integrations', labelZh: '集成市场', labelEn: 'Integrations', icon: Boxes },
      { path: '/admin/alerts', labelZh: '告警中心', labelEn: 'Alert Center', icon: Bell },
    ],
  },
];

function matchPath(pathname: string, target: string, exact?: boolean) {
  if (exact) return pathname === target;
  return pathname === target || pathname.startsWith(target + '/');
}

export function AppLayout() {
  const { user, clear, switchTenant, mustChangePassword, setMustChangePassword } = useAuthStore();
  const navigate = useNavigate();
  const location = useLocation();
  const [switching, setSwitching] = useState(false);
  const [siderCollapsed, setSiderCollapsed] = useState(false);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [adminExpanded, setAdminExpanded] = useState(false);
  const [userMenuOpen, setUserMenuOpen] = useState(false);
  const isMobile = useIsMobile();
  const { t, i18n } = useTranslation();
  const isZh = !i18n.language?.startsWith('en');
  const userMenuRef = useRef<HTMLDivElement | null>(null);

  const roles = user?.roles ?? [];
  const isAdmin = roles.some(r => /admin/i.test(r));
  const adminPathActive = ADMIN_GROUPS.some(g =>
    g.items.some(it => matchPath(location.pathname, it.path)),
  );

  useEffect(() => {
    setMobileMenuOpen(false);
    if (user && mustChangePassword && location.pathname !== '/change-password') {
      navigate('/change-password', { replace: true });
    }
  }, [location.pathname, user, mustChangePassword, navigate]);

  useEffect(() => {
    let cancelled = false;
    if (user && !mustChangePassword) {
      apiClient.get<{ data?: { must_change_password?: boolean } }>('/auth/me')
        .then(r => {
          if (!cancelled && r?.data?.must_change_password) {
            setMustChangePassword(true);
            navigate('/change-password', { replace: true });
          }
        })
        .catch(() => {});
    }
    return () => { cancelled = true; };
  }, []);

  useEffect(() => {
    if (adminPathActive) setAdminExpanded(true);
  }, [adminPathActive]);

  useEffect(() => {
    if (!userMenuOpen) return;
    const onDocClick = (e: MouseEvent) => {
      if (userMenuRef.current && !userMenuRef.current.contains(e.target as Node)) {
        setUserMenuOpen(false);
      }
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setUserMenuOpen(false);
    };
    document.addEventListener('mousedown', onDocClick);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDocClick);
      document.removeEventListener('keydown', onKey);
    };
  }, [userMenuOpen]);

  // 侧边栏展示前 6 个业务表，让用户直接点进常用数据
  const { data: collections } = useQuery({
    queryKey: ['collections', 'sidebar'],
    queryFn: async () => {
      const r = await apiClient.get<{ code: number; data: CollectionMeta[] }>('/collections');
      const list = Array.isArray(r) ? (r as CollectionMeta[]) : (r?.data ?? []);
      return list.filter(c => !/^smoke/i.test(c.name)).slice(0, 6);
    },
    staleTime: 60_000,
    enabled: Boolean(user),
  });

  const handleLogout = () => {
    disconnectStomp();
    clear();
    navigate('/login');
  };

  const currentTitle = (() => {
    for (const it of DAILY_NAV) {
      if (matchPath(location.pathname, it.path)) return isZh ? it.labelZh : it.labelEn;
    }
    for (const g of ADMIN_GROUPS) {
      for (const it of g.items) {
        if (matchPath(location.pathname, it.path)) return isZh ? it.labelZh : it.labelEn;
      }
    }
    if (location.pathname.startsWith('/profile')) return isZh ? '个人中心' : 'Profile';
    if (location.pathname.startsWith('/designer/collections/')) return isZh ? '业务数据表' : 'Business Table';
    return 'DBCool';
  })();

  const renderNavLink = (it: NavEntry) => {
    const Icon = it.icon;
    const active = matchPath(location.pathname, it.path, it.exact);
    return (
      <Link
        key={it.path}
        to={it.path}
        className={`nav-item${active ? ' nav-item-active' : ''}`}
        aria-current={active ? 'page' : undefined}
      >
        <Icon size={17} strokeWidth={active ? 2.2 : 1.8} style={{ flexShrink: 0 }} />
        <span>{isZh ? it.labelZh : it.labelEn}</span>
      </Link>
    );
  };

  const brandLogo = (
    <div
      style={{
        width: 32,
        height: 32,
        borderRadius: 8,
        background: 'linear-gradient(135deg, #2563eb 0%, #3b82f6 100%)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        boxShadow: '0 2px 6px rgba(37,99,235,0.25)',
        flexShrink: 0,
      }}
    >
      <svg width="18" height="18" viewBox="0 0 24 24" fill="none">
        <rect x="3" y="3" width="7.5" height="7.5" rx="2" fill="#fff" />
        <rect x="13.5" y="3" width="7.5" height="7.5" rx="2" fill="#fff" opacity="0.85" />
        <rect x="3" y="13.5" width="7.5" height="7.5" rx="2" fill="#fff" opacity="0.85" />
        <rect x="13.5" y="13.5" width="7.5" height="7.5" rx="2" fill="#fff" />
      </svg>
    </div>
  );

  return (
    <EmbeddedSdkProvider>
      <div className="app-shell">
        {/* 移动端遮罩 */}
        <div
          className={`sider-backdrop${mobileMenuOpen ? ' sider-backdrop-visible' : ''}`}
          onClick={() => setMobileMenuOpen(false)}
        />

        {/* 左侧导航栏 */}
        <aside
          className={`app-sider${mobileMenuOpen ? ' app-sider-open' : ''}`}
          style={!isMobile && siderCollapsed ? { transform: 'translateX(-100%)' } : undefined}
          aria-label="主导航"
        >
          <div className="app-sider-brand">
            {brandLogo}
            <div style={{ display: 'flex', flexDirection: 'column', lineHeight: 1.2 }}>
              <span style={{ fontSize: 19, fontWeight: 700, color: '#0f172a', letterSpacing: '-0.02em' }}>DBCool</span>
              <span style={{ fontSize: 11, color: 'var(--color-text-muted)', marginTop: 2 }}>
                {isZh ? '业务协同平台' : 'Business Suite'}
              </span>
            </div>
          </div>

          <nav className="app-sider-nav">
            <div style={{ padding: '4px 0 2px' }}>
              {DAILY_NAV.map(renderNavLink)}
            </div>

            {collections && collections.length > 0 && (
              <div>
                <div className="nav-group-title">{isZh ? '常用数据表' : 'MY TABLES'}</div>
                {collections.map((c) => {
                  const to = `/designer/collections/${c.name}`;
                  const active = location.pathname.startsWith(to);
                  return (
                    <Link key={c.id || c.name} to={to} className={`nav-item${active ? ' nav-item-active' : ''}`}>
                      <Table2 size={16} strokeWidth={1.8} style={{ flexShrink: 0 }} />
                      <span style={{ overflow: 'hidden', textOverflow: 'ellipsis' }}>{c.title || c.name}</span>
                    </Link>
                  );
                })}
              </div>
            )}
          </nav>

          {/* 管理后台收口在左下角（仅管理员可见） */}
          <div className="app-sider-footer">
            {isAdmin && (
              <div style={{ marginBottom: 4 }}>
                <button
                  type="button"
                  className={`nav-item${adminPathActive ? ' nav-item-active' : ''}`}
                  onClick={() => setAdminExpanded(v => !v)}
                  aria-expanded={adminExpanded}
                >
                  <Settings size={17} style={{ flexShrink: 0 }} />
                  <span style={{ flex: 1 }}>{isZh ? '管理后台' : 'Admin Console'}</span>
                  {adminExpanded ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
                </button>
                {adminExpanded && (
                  <div style={{ paddingLeft: 8, marginTop: 2 }}>
                    {ADMIN_GROUPS.map((g) => (
                      <div key={g.titleZh}>
                        <div className="nav-group-title" style={{ padding: '8px 12px 4px', fontSize: 10.5 }}>
                          {isZh ? g.titleZh : g.titleEn}
                        </div>
                        {g.items.map(renderNavLink)}
                      </div>
                    ))}
                  </div>
                )}
              </div>
            )}
            <Link to="/profile" className={`nav-item${location.pathname.startsWith('/profile') ? ' nav-item-active' : ''}`}>
              <UserIcon size={17} style={{ flexShrink: 0 }} />
              <span>{isZh ? '个人中心' : 'Profile'}</span>
            </Link>
          </div>
        </aside>

        {/* 右侧主体 */}
        <div className={`app-body${!isMobile && siderCollapsed ? ' app-body-collapsed' : ''}`}>
          <header className="app-header" style={{ padding: '0 20px', gap: 16, position: 'sticky' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: isMobile ? 8 : 12, minWidth: 0, flexShrink: 1, overflow: 'hidden' }}>
              <button
                type="button"
                aria-label={isZh ? '切换侧边栏' : 'Toggle sidebar'}
                onClick={() => {
                  if (isMobile) setMobileMenuOpen(v => !v);
                  else setSiderCollapsed(v => !v);
                }}
                style={{
                  width: 34,
                  height: 34,
                  borderRadius: 8,
                  border: 'none',
                  background: 'transparent',
                  color: 'var(--color-text-secondary)',
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  cursor: 'pointer',
                }}
              >
                {isMobile ? (
                  <Menu size={20} />
                ) : siderCollapsed ? (
                  <PanelLeftOpen size={20} />
                ) : (
                  <PanelLeftClose size={20} />
                )}
              </button>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 14, whiteSpace: 'nowrap', minWidth: 0, overflow: 'hidden' }}>
                {!isMobile && <Link to="/home" style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>DBCool</Link>}
                {!isMobile && <span style={{ color: 'var(--color-text-disabled)' }}>/</span>}
                <strong style={{ color: 'var(--color-text-primary)', fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis' }}>{currentTitle}</strong>
              </div>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: isMobile ? 4 : 10, flexShrink: 0 }}>
              <GlobalSearchPanel />
              <NotificationBell />

              <div ref={userMenuRef} style={{ position: 'relative', marginLeft: 2 }}>
                <button
                  type="button"
                  onClick={() => setUserMenuOpen(v => !v)}
                  aria-haspopup="menu"
                  aria-expanded={userMenuOpen}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: isMobile ? 2 : 8,
                    padding: isMobile ? 4 : '4px 8px 4px 4px',
                    borderRadius: 999,
                    border: '1px solid transparent',
                    background: userMenuOpen ? '#f1f5f9' : 'transparent',
                    cursor: 'pointer',
                    color: 'var(--color-text-primary)',
                  }}
                >
                  <span
                    style={{
                      width: 30,
                      height: 30,
                      borderRadius: '50%',
                      background: 'linear-gradient(135deg, #2563eb, #60a5fa)',
                      color: '#ffffff',
                      fontSize: 13,
                      fontWeight: 600,
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                    }}
                  >
                    {(user?.username ?? t('im.guest')).slice(0, 1).toUpperCase()}
                  </span>
                  {!isMobile && (
                    <span style={{ fontSize: 13, fontWeight: 500, maxWidth: 120, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {user?.username ?? t('im.guest')}
                    </span>
                  )}
                  <ChevronDown size={14} color="var(--color-text-muted)" />
                </button>

                {userMenuOpen && (
                  <div
                    role="menu"
                    style={{
                      position: 'absolute',
                      right: 0,
                      top: 'calc(100% + 8px)',
                      width: 248,
                      background: '#ffffff',
                      borderRadius: 12,
                      border: '1px solid var(--color-border-light)',
                      boxShadow: '0 12px 32px rgba(15,23,42,0.14)',
                      padding: 6,
                      zIndex: 500,
                    }}
                  >
                    <div style={{ padding: '10px 12px 12px', borderBottom: '1px solid var(--color-border-light)', marginBottom: 4 }}>
                      <div style={{ fontSize: 14, fontWeight: 600, color: 'var(--color-text-primary)' }}>
                        {user?.username ?? t('im.guest')}
                      </div>
                      <div style={{ fontSize: 12, color: 'var(--color-text-muted)', marginTop: 4 }}>
                        {isZh ? '工作空间：' : 'Workspace: '}
                        {user?.tenant_id === 'tenant_default' || !user?.tenant_id
                          ? (isZh ? '默认组织' : 'Default Org')
                          : user.tenant_id}
                      </div>
                      {roles.length > 0 && (
                        <div style={{ marginTop: 6, display: 'flex', flexWrap: 'wrap', gap: 4 }}>
                          {roles.map(r => (
                            <span
                              key={r}
                              style={{
                                fontSize: 11,
                                padding: '1px 7px',
                                borderRadius: 4,
                                background: '#eff6ff',
                                color: '#1d4ed8',
                              }}
                            >
                              {r === 'admin' || r === 'ROLE_ADMIN' ? (isZh ? '管理员' : 'Admin') : r}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>

                    <button
                      type="button"
                      role="menuitem"
                      className="nav-item"
                      onClick={() => { setUserMenuOpen(false); navigate('/profile'); }}
                    >
                      <UserIcon size={16} />
                      <span>{isZh ? '个人中心' : 'Profile'}</span>
                    </button>

                    <button
                      type="button"
                      role="menuitem"
                      className="nav-item"
                      onClick={() => { setUserMenuOpen(false); navigate('/change-password'); }}
                    >
                      <KeyRound size={16} />
                      <span>{isZh ? '修改密码' : 'Change password'}</span>
                    </button>

                    {user && (
                      <button
                        type="button"
                        role="menuitem"
                        className="nav-item"
                        onClick={() => { setUserMenuOpen(false); setSwitching(true); }}
                      >
                        <Globe size={16} />
                        <span>{isZh ? '切换工作空间' : 'Switch workspace'}</span>
                      </button>
                    )}

                    <button
                      type="button"
                      role="menuitem"
                      className="nav-item"
                      onClick={() => changeLanguage(isZh ? 'en-US' : 'zh-CN')}
                    >
                      <Languages size={16} />
                      <span>{isZh ? '切换为 English' : '切换为中文'}</span>
                    </button>

                    <div style={{ height: 1, background: 'var(--color-border-light)', margin: '4px 6px' }} />
                    <button
                      type="button"
                      role="menuitem"
                      className="nav-item"
                      onClick={handleLogout}
                      style={{ color: '#dc2626' }}
                    >
                      <LogOut size={16} />
                      <span>{t('im.logout')}</span>
                    </button>
                  </div>
                )}
              </div>
            </div>
          </header>

          <QueryClientProvider client={queryClient}>
            <main className="app-main">
              <Outlet />
            </main>
          </QueryClientProvider>

          {isMobile && (
            <nav
              className="app-footer"
              style={{
                display: 'flex',
                padding: 0,
                background: '#ffffff',
                borderTop: '1px solid var(--color-border-light)',
                position: 'fixed',
                left: 0,
                right: 0,
                bottom: 0,
                zIndex: 250,
              }}
            >
              {MOBILE_BOTTOM_NAV.map((item) => {
                const Icon = item.icon;
                const active = matchPath(location.pathname, item.path);
                return (
                  <button
                    key={item.path}
                    onClick={() => navigate(item.path)}
                    aria-label={item.label}
                    aria-current={active ? 'page' : undefined}
                    style={{
                      flex: 1,
                      background: 'none',
                      border: 'none',
                      color: active ? 'var(--color-primary-500)' : 'var(--color-text-muted)',
                      cursor: 'pointer',
                      padding: '6px 4px',
                      minHeight: 52,
                      display: 'flex',
                      flexDirection: 'column',
                      alignItems: 'center',
                      justifyContent: 'center',
                      gap: 2,
                      fontSize: 11,
                      fontWeight: active ? 600 : 400,
                    }}
                  >
                    <Icon size={19} />
                    {item.label}
                  </button>
                );
              })}
            </nav>
          )}
        </div>
      </div>

      {/* 切换组织弹窗 */}
      {switching && user && (
        <div
          role="dialog"
          onClick={() => setSwitching(false)}
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(15, 23, 42, 0.35)',
            display: 'flex',
            justifyContent: 'center',
            alignItems: 'center',
            zIndex: 1000,
            padding: 16,
          }}
        >
          <div
            onClick={(e) => e.stopPropagation()}
            style={{
              background: '#ffffff',
              padding: 24,
              width: 420,
              maxWidth: '100%',
              borderRadius: 14,
              boxShadow: '0 20px 48px rgba(15,23,42,0.2)',
            }}
          >
            <h3 style={{ marginTop: 0, marginBottom: 8, color: 'var(--color-text-primary)' }}>
              {isZh ? '切换工作空间' : t('im.switchApp')}
            </h3>
            <p style={{ color: 'var(--color-text-muted)', fontSize: 13, margin: 0 }}>
              {isZh ? '选择要进入的组织工作空间，切换后页面将重新加载。' : t('im.switchAppHint')}
            </p>
            <TenantSwitcher
              currentTenantId={user.tenant_id}
              onSelect={(tenantId) => {
                switchTenant(tenantId);
                window.location.reload();
              }}
              onClose={() => setSwitching(false)}
            />
          </div>
        </div>
      )}
    </EmbeddedSdkProvider>
  );
}

/** US-504: 租户切换选择器 */
function TenantSwitcher({
  currentTenantId,
  onSelect,
  onClose,
}: {
  currentTenantId: string;
  onSelect: (tenantId: string) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const [tenants, setTenants] = useState<Array<{ id: string; name: string }>>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    (async () => {
      try {
        setLoading(true);
        const token = localStorage.getItem('nocobase_access_token');
        const headers: Record<string, string> = {};
        if (token) headers.Authorization = `Bearer ${token}`;
        const r = await fetch('/api/admin/tenants', { headers });
        const d = await r.json();
        const list = (d.data || []).filter((t: { id: string; status: string }) => t.status === 'ACTIVE');
        setTenants(list.map((t: { id: string; name: string }) => ({ id: t.id, name: t.name })));
      } catch (e) {
        setError((e as Error).message);
      } finally {
        setLoading(false);
      }
    })();
  }, []);

  return (
    <div style={{ marginTop: 12 }}>
      {error && (
        <div style={{ padding: 8, background: '#fef2f2', color: '#dc2626', borderRadius: 'var(--radius-sm)', fontSize: 12 }}>
          {error}
        </div>
      )}
      {loading ? (
        <p style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>{t('im.loadingApps')}</p>
      ) : tenants.length === 0 ? (
        <p style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>{t('im.noApps')}</p>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          {tenants.map((tn) => {
            const isCurrent = tn.id === currentTenantId;
            const friendlyName = tn.id === 'tenant_default' ? `${tn.name}（默认）` : tn.name;
            return (
              <button
                key={tn.id}
                onClick={() => onSelect(tn.id)}
                style={{
                  padding: '10px 12px',
                  background: isCurrent ? '#eff6ff' : '#f8fafc',
                  color: isCurrent ? 'var(--color-primary-600)' : 'var(--color-text-primary)',
                  border: `1px solid ${isCurrent ? 'var(--color-primary-500)' : 'var(--color-border-light)'}`,
                  borderRadius: 'var(--radius-md)',
                  cursor: 'pointer',
                  textAlign: 'left',
                  fontSize: 13,
                }}
              >
                <strong>{isCurrent ? '✓ ' : ''}{friendlyName}</strong>
              </button>
            );
          })}
        </div>
      )}
      <div style={{ marginTop: 14, display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
        <button
          onClick={onClose}
          style={{
            padding: '6px 14px',
            background: '#f1f5f9',
            color: 'var(--color-text-primary)',
            border: 'none',
            borderRadius: 'var(--radius-sm)',
            cursor: 'pointer',
          }}
        >
          {t('im.close')}
        </button>
      </div>
    </div>
  );
}
