import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { Table2, Search, Plus, ArrowRight, Briefcase, Users, FileSpreadsheet } from 'lucide-react';
import apiClient from '@/api/client';
import type { CollectionMeta } from '@/types/collection';
import { useAuthStore } from '@/stores/auth';

const PALETTE = [
  { bg: '#eff6ff', fg: '#2563eb', icon: Briefcase },
  { bg: '#ecfdf5', fg: '#059669', icon: Users },
  { bg: '#fff7ed', fg: '#ea580c', icon: FileSpreadsheet },
  { bg: '#f5f3ff', fg: '#7c3aed', icon: Table2 },
];

export function BusinessAppsPage() {
  const navigate = useNavigate();
  const user = useAuthStore(s => s.user);
  const isAdmin = (user?.roles ?? []).some(r => /admin/i.test(r));
  const [keyword, setKeyword] = useState('');

  const { data, isLoading } = useQuery({
    queryKey: ['collections', 'business-apps-page'],
    queryFn: async () => {
      const r = await apiClient.get<CollectionMeta[] | { data?: CollectionMeta[] }>('/collections');
      return Array.isArray(r) ? r : (r?.data ?? []);
    },
  });

  const apps = (data ?? []).filter(c => !/^smoke/i.test(c.name) && !/^hack_/i.test(c.name));
  const filtered = apps.filter(c =>
    !keyword.trim() || (c.title || '').includes(keyword.trim()) || c.name.toLowerCase().includes(keyword.trim().toLowerCase())
  );

  return (
    <div style={{ maxWidth: 1180, margin: '0 auto' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 14, marginBottom: 20 }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 22, fontWeight: 700, color: '#1e293b' }}>业务应用</h1>
          <p style={{ margin: '6px 0 0', fontSize: 13, color: '#64748b' }}>选择一个业务应用录入、查询和管理数据，或将其提交审批。</p>
        </div>
        <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
          <div style={{ position: 'relative' }}>
            <Search size={15} style={{ position: 'absolute', left: 11, top: 9, color: '#94a3b8' }} />
            <input
              value={keyword}
              onChange={e => setKeyword(e.target.value)}
              placeholder="搜索应用名称…"
              style={{ padding: '8px 12px 8px 32px', borderRadius: 8, border: '1px solid var(--color-border-medium)', background: '#fff', fontSize: 13, width: 200, outline: 'none' }}
            />
          </div>
          {isAdmin && (
            <button
              type="button"
              onClick={() => navigate('/designer/schemas/new')}
              style={{ display: 'inline-flex', alignItems: 'center', gap: 5, padding: '8px 15px', borderRadius: 8, border: 'none', background: '#2563eb', color: '#fff', fontSize: 13, fontWeight: 600, cursor: 'pointer' }}
            >
              <Plus size={15} /> 新建业务应用
            </button>
          )}
        </div>
      </div>

      {isLoading ? (
        <div style={{ padding: 40, textAlign: 'center', color: '#64748b', fontSize: 14 }}>正在加载业务应用…</div>
      ) : filtered.length === 0 ? (
        <div style={{ background: '#fff', border: '1px solid var(--color-border-light)', borderRadius: 14, padding: '56px 24px', textAlign: 'center' }}>
          <div style={{ width: 56, height: 56, borderRadius: 16, background: '#eff6ff', color: '#2563eb', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', marginBottom: 14 }}>
            <Table2 size={28} />
          </div>
          <h3 style={{ margin: '0 0 8px', fontSize: 16, color: '#1e293b' }}>{keyword ? '没有找到匹配的业务应用' : '暂无业务应用'}</h3>
          <p style={{ margin: 0, fontSize: 13, color: '#64748b' }}>{keyword ? '请尝试更换关键词搜索。' : isAdmin ? '点击右上角「新建业务应用」快速创建。' : '请联系管理员为你创建并开通业务应用。'}</p>
        </div>
      ) : (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))', gap: 16 }}>
          {filtered.map((c, idx) => {
            const p = PALETTE[idx % PALETTE.length];
            const Icon = p.icon;
            return (
              <Link
                key={c.id || c.name}
                to={`/designer/collections/${c.name}`}
                style={{
                  background: '#fff', border: '1px solid var(--color-border-light)', borderRadius: 14,
                  padding: '20px', textDecoration: 'none', color: 'inherit', display: 'block',
                  transition: 'all .16s ease',
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start' }}>
                  <span style={{ width: 44, height: 44, borderRadius: 12, background: p.bg, color: p.fg, display: 'inline-flex', alignItems: 'center', justifyContent: 'center' }}>
                    <Icon size={22} />
                  </span>
                  <ArrowRight size={16} style={{ color: '#94a3b8' }} />
                </div>
                <div style={{ marginTop: 14, fontSize: 15.5, fontWeight: 600, color: '#1e293b' }}>{c.title || c.name}</div>
                <div style={{ marginTop: 6, fontSize: 12.5, color: '#64748b', lineHeight: 1.55, minHeight: 36 }}>
                  {c.description || `包含 ${c.fields?.length || 0} 个业务字段，点击进入录入数据`}
                </div>
                <div style={{ marginTop: 14, paddingTop: 10, borderTop: '1px solid #f1f5f9', display: 'flex', justifyContent: 'space-between', fontSize: 12, color: '#94a3b8' }}>
                  <span>{c.name}</span>
                  <span style={{ color: '#2563eb' }}>进入应用</span>
                </div>
              </Link>
            );
          })}
        </div>
      )}
    </div>
  );
}
