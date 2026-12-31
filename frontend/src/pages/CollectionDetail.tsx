import { useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import {
  ArrowLeft, Plus, Pencil, FileText, LayoutGrid, Table2, CheckCircle2,
  Search, Download, Upload, Trash2, ArrowUpDown, Send, ChevronLeft, ChevronRight, RefreshCw,
} from 'lucide-react';
import apiClient from '@/api/client';
import type { CollectionMeta, FieldDef } from '@/types/collection';
import type { FormMeta } from '@/types/form';
import type { ViewMeta } from '@/types/view';
import { useAuthStore } from '@/stores/auth';

type RecordRow = { id: string } & Record<string, unknown>;

const inputStyle: React.CSSProperties = {
  width: '100%',
  maxWidth: 460,
  padding: '9px 12px',
  fontSize: 14,
  borderRadius: 8,
  border: '1px solid var(--color-border-medium)',
  background: '#ffffff',
  color: 'var(--color-text-primary)',
  boxSizing: 'border-box',
  outline: 'none',
};

function resolveFields(meta: CollectionMeta): FieldDef[] {
  if (Array.isArray(meta.fields) && meta.fields.length > 0) return meta.fields;
  if (typeof meta.fields_json === 'string') {
    try {
      const parsed = JSON.parse(meta.fields_json);
      if (Array.isArray(parsed)) return parsed;
    } catch { /* ignore */ }
  }
  return meta.fields ?? [];
}

function selectChoices(f: FieldDef): string[] {
  const opts = f.options as Record<string, unknown> | undefined;
  const raw = (Array.isArray(opts?.choices) ? opts!.choices : Array.isArray(opts?.options) ? opts!.options : null) as unknown[] | null;
  if (!raw) return [];
  return raw.map(x => (typeof x === 'string' ? x : String((x as Record<string, unknown>)?.label ?? (x as Record<string, unknown>)?.value ?? ''))).filter(Boolean);
}

const PAGE_SIZE = 20;
const SYSTEM_FIELDS = ['autonumber', 'createdTime', 'lastModifiedTime', 'createdBy', 'lastModifiedBy'];

function toRecordPayload(formData: Record<string, string>, fields: FieldDef[]): Record<string, unknown> {
  const data: Record<string, unknown> = {};
  for (const f of fields) {
    if (SYSTEM_FIELDS.includes(f.type)) continue;
    const v = formData[f.name];
    if (v !== undefined && v !== '') {
      data[f.name] = (f.type === 'number' || f.type === 'currency' || f.type === 'percent' || f.type === 'rating') ? Number(v) : v;
    }
  }
  return data;
}

export function CollectionDetailPage() {
  const { t } = useTranslation();
  const { name } = useParams<{ name: string }>();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const user = useAuthStore(s => s.user);
  const isAdmin = (user?.roles ?? []).some(r => /admin/i.test(r));
  const [showForm, setShowForm] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [formData, setFormData] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<{ type: 'ok' | 'err'; text: string } | null>(null);
  const [keyword, setKeyword] = useState('');
  const [searchInput, setSearchInput] = useState('');
  const [sortBy, setSortBy] = useState<string>('-created_at');
  const [page, setPage] = useState(1);
  const [showTemplates, setShowTemplates] = useState(false);
  const [selectedTemplateId, setSelectedTemplateId] = useState('');
  const [submittingApproval, setSubmittingApproval] = useState(false);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const { data: metaData, isLoading: metaLoading } = useQuery({
    queryKey: ['collection', name],
    queryFn: async () => {
      const res = await apiClient.get<CollectionMeta | { data: CollectionMeta }>(`/collections/${name}`);
      return ((res as { data?: CollectionMeta })?.data ?? res) as CollectionMeta;
    },
    enabled: !!name,
  });

  const { data: formsData } = useQuery({
    queryKey: ['forms', name],
    queryFn: async () => {
      const res = await apiClient.get<FormMeta[] | { data: FormMeta[] }>(`/forms?collection=${name}`);
      return (Array.isArray(res) ? res : ((res as { data?: FormMeta[] })?.data ?? []));
    },
    enabled: !!name,
  });

  const { data: viewsData } = useQuery({
    queryKey: ['views', name],
    queryFn: async () => {
      const res = await apiClient.get<ViewMeta[] | { data: ViewMeta[] }>(`/views?collection=${name}`);
      return (Array.isArray(res) ? res : ((res as { data?: ViewMeta[] })?.data ?? []));
    },
    enabled: !!name,
  });

  const { data: recordsData, isFetching } = useQuery({
    queryKey: ['records', name, keyword, sortBy, page],
    queryFn: async () => {
      const params = new URLSearchParams({ page: String(page), pageSize: String(PAGE_SIZE) });
      if (keyword) params.set('keyword', keyword);
      if (sortBy) params.set('sort', sortBy);
      const res = await apiClient.get<{ data?: RecordRow[]; total?: number; hasNext?: boolean }>(`/collections/${name}/records/page?${params.toString()}`);
      return {
        rows: res?.data ?? [],
        total: res?.total ?? (res?.data?.length ?? 0),
        hasNext: res?.hasNext ?? ((res?.data?.length ?? 0) >= PAGE_SIZE),
      };
    },
    enabled: !!name,
  });

  const { data: templatesData } = useQuery({
    queryKey: ['approval-templates', 'for-collection', name],
    queryFn: async () => {
      const res = await apiClient.get<{ data?: { id: string; name: string; bindCollection?: string | null }[] }>('/approvals/templates');
      const list = res?.data ?? [];
      return list.filter(t => t.bindCollection === name);
    },
    enabled: showTemplates,
  });

  const saveMutation = useMutation({
    mutationFn: async ({ payload, editId }: { payload: Record<string, unknown>; editId: string | null }) => {
      if (editId) {
        return apiClient.put(`/collections/${name}/records/${editId}`, payload);
      }
      return apiClient.post<{ id: string }>(`/collections/${name}/records`, payload);
    },
    onSuccess: (_res, vars) => {
      queryClient.invalidateQueries({ queryKey: ['records', name] });
      setShowForm(false);
      setEditingId(null);
      setFormData({});
      setBanner({ type: 'ok', text: vars.editId ? '记录已更新保存。' : '保存成功！新记录已显示在下方列表中。' });
    },
    onError: (err) => {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setBanner({ type: 'err', text: msg || '保存失败，请检查必填项和字段格式' });
    },
  });

  const deleteMutation = useMutation({
    mutationFn: async (id: string) => apiClient.delete(`/collections/${name}/records/${id}`),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['records', name] });
      setBanner({ type: 'ok', text: '已删除该记录（可在回收站恢复）。' });
    },
    onError: (err) => {
      const msg = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setBanner({ type: 'err', text: msg || '删除失败：您只能删除本人创建的记录' });
    },
  });

  const handleImportFile = async (file: File) => {
    try {
      const fd = new FormData();
      fd.append('file', file);
      const res = await apiClient.post<{ data?: { success: number; failed: number; errors?: { row: number; error: string }[] }; message?: string }>(`/collections/${name}/import`, fd);
      const d = (res?.data ?? res) as unknown as { success: number; failed: number; errors?: { row: number; error: string }[] };
      queryClient.invalidateQueries({ queryKey: ['records', name] });
      setBanner({
        type: d.failed > 0 ? 'err' : 'ok',
        text: `导入完成：成功 ${d.success} 条，失败 ${d.failed} 条${d.errors?.[0] ? `（首条错误：第${d.errors[0].row}行 ${d.errors[0].error}）` : ''}`,
      });
    } catch (e) {
      const msg = (e as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setBanner({ type: 'err', text: msg || '导入失败，请使用标准 CSV 模板（仅管理员可批量导入）' });
    }
  };

  const exportCsv = () => {
    const token = localStorage.getItem('nocobase_access_token');
    const base = import.meta.env.VITE_API_BASE_URL || '/api';
    fetch(`${base}/collections/${name}/export?limit=5000`, { headers: token ? { Authorization: `Bearer ${token}` } : {} })
      .then(r => {
        if (!r.ok) throw new Error('导出失败');
        return r.blob();
      })
      .then(blob => {
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `${name}.csv`;
        a.click();
        URL.revokeObjectURL(url);
      })
      .catch(() => setBanner({ type: 'err', text: '导出失败，请检查网络或权限' }));
  };

  const submitToApproval = async (recordId: string) => {
    if (!selectedTemplateId) return;
    setSubmittingApproval(true);
    try {
      await apiClient.post('/approvals', {
        templateId: selectedTemplateId,
        formData: { title: `申请审批记录 ${recordId.slice(0, 8)}`, bizRecordId: recordId },
        bizRecordId: recordId,
        ccUserIds: [],
      });
      queryClient.invalidateQueries({ queryKey: ['records', name] });
      setShowTemplates(false);
      setSelectedTemplateId('');
      setBanner({ type: 'ok', text: '已提交审批！审批进度和结果将自动同步到该条记录。' });
    } catch (e) {
      const msg = (e as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setBanner({ type: 'err', text: msg || '提交审批失败' });
    } finally {
      setSubmittingApproval(false);
    }
  };

  if (metaLoading) return <p style={{ color: 'var(--color-text-muted)', padding: 24 }}>{t('common.loading')}</p>;
  if (!metaData) return <p style={{ padding: 24 }}>{t('collectionDetail.notFound')}</p>;
  const meta = metaData;
  const fields = resolveFields(meta);
  const forms = formsData ?? [];
  const views = viewsData ?? [];
  const rawRecords: RecordRow[] = recordsData?.rows ?? [];
  const serverTotal = recordsData?.total ?? 0;
  const hasNext = recordsData?.hasNext ?? false;
  const effectiveTotal = serverTotal;
  const totalPages = Math.max(1, Math.ceil(Math.max(effectiveTotal, rawRecords.length) / PAGE_SIZE));

  const editableFields = fields.filter(f => !SYSTEM_FIELDS.includes(f.type));
  const tableFields = editableFields.slice(0, 8);
  const hasBizStatusField = editableFields.some(f => f.name === 'status');

  const openCreate = () => {
    setEditingId(null);
    setFormData({});
    setShowForm(true);
    setBanner(null);
  };

  const openEdit = (r: RecordRow) => {
    const next: Record<string, string> = {};
    for (const f of editableFields) {
      const v = r[f.name];
      next[f.name] = v === undefined || v === null ? '' : String(v);
    }
    setFormData(next);
    setEditingId(r.id);
    setShowForm(true);
    setBanner(null);
  };

  const handleSubmitRecord = () => {
    const missing = editableFields.find(f => f.required && !String(formData[f.name] ?? '').trim());
    if (missing) {
      setBanner({ type: 'err', text: `请填写必填项：${missing.label || missing.name}` });
      return;
    }
    saveMutation.mutate({ payload: toRecordPayload(formData, fields), editId: editingId });
  };

  const toggleSort = (fieldName: string) => {
    setPage(1);
    if (sortBy === fieldName) setSortBy(`-${fieldName}`);
    else if (sortBy === `-${fieldName}`) setSortBy(fieldName);
    else setSortBy(fieldName);
  };

  const relatedTemplates = templatesData ?? [];

  return (
    <div style={{ maxWidth: 1240, margin: '0 auto' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
        <button
          onClick={() => navigate('/home')}
          style={{ display: 'inline-flex', alignItems: 'center', gap: 4, background: 'none', border: 'none', color: 'var(--color-text-muted)', cursor: 'pointer', fontSize: 13, padding: 0 }}
        >
          <ArrowLeft size={15} /> 返回工作台
        </button>
        <span style={{ fontSize: 12, color: '#94a3b8' }}>{isAdmin ? '管理员：拥有全部数据管理权限' : '普通成员：可录入数据，仅可修改本人创建的记录'}</span>
      </div>

      <div
        style={{
          background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 14,
          padding: '20px 24px', display: 'flex', justifyContent: 'space-between', alignItems: 'center',
          flexWrap: 'wrap', gap: 14, marginBottom: 16,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 13 }}>
          <span style={{ width: 46, height: 46, borderRadius: 12, background: '#eff6ff', color: '#2563eb', display: 'inline-flex', alignItems: 'center', justifyContent: 'center' }}>
            <Table2 size={23} />
          </span>
          <div>
            <h1 style={{ margin: 0, fontSize: 21, fontWeight: 700, color: 'var(--color-text-primary)' }}>{meta.title || meta.name}</h1>
            <p style={{ margin: '4px 0 0', fontSize: 12.5, color: 'var(--color-text-muted)' }}>
              {meta.description || `共 ${fields.length} 个字段，支持在线录入、搜索、导入导出和关联审批`}
            </p>
          </div>
        </div>

        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          {isAdmin && (
            <Link to={`/designer/schemas/${meta.name}/edit`} style={{ display: 'inline-flex', alignItems: 'center', gap: 5, padding: '8px 12px', background: '#ffffff', border: '1px solid var(--color-border-medium)', color: 'var(--color-text-secondary)', textDecoration: 'none', borderRadius: 8, fontSize: 12.5 }}>
              <Pencil size={13} /> 字段设置
            </Link>
          )}
          <button
            type="button"
            onClick={() => fileInputRef.current?.click()}
            title={isAdmin ? '导入 CSV 数据文件' : '批量导入（需管理员权限）'}
            style={{ display: 'inline-flex', alignItems: 'center', gap: 5, padding: '8px 12px', background: '#fff', border: '1px solid var(--color-border-medium)', color: 'var(--color-text-secondary)', borderRadius: 8, fontSize: 12.5, cursor: 'pointer' }}
          >
            <Upload size={14} /> 导入
          </button>
          <input
            ref={fileInputRef}
            type="file"
            accept=".csv,text/csv"
            style={{ display: 'none' }}
            onChange={e => {
              const f = e.target.files?.[0];
              if (f) void handleImportFile(f);
              e.target.value = '';
            }}
          />
          <button
            type="button"
            onClick={exportCsv}
            style={{ display: 'inline-flex', alignItems: 'center', gap: 5, padding: '8px 12px', background: '#fff', border: '1px solid var(--color-border-medium)', color: 'var(--color-text-secondary)', borderRadius: 8, fontSize: 12.5, cursor: 'pointer' }}
          >
            <Download size={14} /> 导出 CSV
          </button>
          <button
            onClick={() => (showForm ? setShowForm(false) : openCreate())}
            style={{ display: 'inline-flex', alignItems: 'center', gap: 5, padding: '8px 16px', background: showForm ? '#f1f5f9' : '#2563eb', color: showForm ? 'var(--color-text-primary)' : '#ffffff', border: 'none', borderRadius: 8, fontSize: 13, fontWeight: 600, cursor: 'pointer' }}
          >
            <Plus size={16} /> {showForm ? t('common.cancel') : '新增记录'}
          </button>
        </div>
      </div>

      {(forms.length > 0 || views.length > 0) && (
        <div style={{ marginBottom: 16, padding: '12px 16px', background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
          <span style={{ fontSize: 12.5, color: 'var(--color-text-muted)', fontWeight: 500 }}>关联表单 / 视图：</span>
          {forms.map((f) => (
            <Link key={f.id} to={`/forms/${f.id}/fill`} style={{ padding: '5px 12px', background: '#eff6ff', border: '1px solid #bfdbfe', borderRadius: 8, color: '#1d4ed8', textDecoration: 'none', fontSize: 12.5 }}>
              📝 {f.title || '填写表单'}
            </Link>
          ))}
          {views.map((v) => (
            <Link key={v.id} to={`/views/${v.id}/run`} style={{ padding: '5px 12px', background: '#f0fdf4', border: '1px solid #bbf7d0', borderRadius: 8, color: '#15803d', textDecoration: 'none', fontSize: 12.5 }}>
              📊 {v.title} ({v.type})
            </Link>
          ))}
        </div>
      )}

      {banner && (
        <div style={{ marginBottom: 14, padding: '10px 14px', borderRadius: 8, fontSize: 13, background: banner.type === 'ok' ? '#ecfdf5' : '#fef2f2', color: banner.type === 'ok' ? '#059669' : '#dc2626', display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ display: 'flex', alignItems: 'center', gap: 6 }}>{banner.type === 'ok' && <CheckCircle2 size={15} />}{banner.text}</span>
          <button type="button" onClick={() => setBanner(null)} style={{ border: 'none', background: 'none', color: 'inherit', cursor: 'pointer', fontSize: 14 }}>×</button>
        </div>
      )}

      {showForm && (
        <div style={{ marginBottom: 18, padding: '22px 24px', background: '#ffffff', border: '1px solid rgba(37,99,235,0.28)', borderRadius: 12, boxShadow: '0 4px 16px rgba(37,99,235,0.06)' }}>
          <h3 style={{ margin: '0 0 18px', fontSize: 16, fontWeight: 600 }}>{editingId ? '编辑记录' : '填写新记录'}</h3>
          {editableFields.length === 0 ? (
            <p style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>当前数据表尚未定义业务字段，请联系管理员添加字段。</p>
          ) : (
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(270px, 1fr))', gap: '14px 24px' }}>
              {editableFields.map((f) => {
                const choices = f.type === 'select' ? selectChoices(f) : [];
                return (
                  <div key={f.name}>
                    <label style={{ display: 'block', marginBottom: 6, fontSize: 13, fontWeight: 500, color: 'var(--color-text-secondary)' }}>
                      {f.label || f.name} {f.required && <span style={{ color: '#dc2626' }}>*</span>}
                    </label>
                    {choices.length > 0 ? (
                      <select value={formData[f.name] ?? ''} onChange={(e) => setFormData({ ...formData, [f.name]: e.target.value })} style={{ ...inputStyle, maxWidth: 'none' }}>
                        <option value="">请选择</option>
                        {choices.map(c => <option key={c} value={c}>{c}</option>)}
                      </select>
                    ) : f.type === 'boolean' ? (
                      <select value={formData[f.name] ?? ''} onChange={(e) => setFormData({ ...formData, [f.name]: e.target.value })} style={{ ...inputStyle, maxWidth: 'none' }}>
                        <option value="">请选择</option>
                        <option value="true">是</option>
                        <option value="false">否</option>
                      </select>
                    ) : (f.type as string) === 'textarea' || (f.type as string) === 'richText' ? (
                      <textarea rows={2} value={formData[f.name] ?? ''} onChange={(e) => setFormData({ ...formData, [f.name]: e.target.value })} style={{ ...inputStyle, maxWidth: 'none', resize: 'vertical' }} />
                    ) : (
                      <input
                        type={f.type === 'number' || f.type === 'currency' || f.type === 'percent' ? 'number' : f.type === 'date' ? 'date' : f.type === 'datetime' ? 'datetime-local' : f.type === 'phone' ? 'tel' : f.type === 'email' ? 'email' : 'text'}
                        placeholder={f.type === 'phone' ? '请输入 11 位手机号' : `请输入${f.label || ''}`}
                        value={formData[f.name] ?? ''}
                        onChange={(e) => setFormData({ ...formData, [f.name]: e.target.value })}
                        style={{ ...inputStyle, maxWidth: 'none' }}
                      />
                    )}
                  </div>
                );
              })}
            </div>
          )}
          <div style={{ marginTop: 20, display: 'flex', alignItems: 'center', gap: 12 }}>
            <button
              onClick={handleSubmitRecord}
              disabled={saveMutation.isPending || editableFields.length === 0}
              style={{ padding: '9px 26px', fontSize: 14, fontWeight: 600, background: saveMutation.isPending ? '#93c5fd' : '#2563eb', color: '#ffffff', border: 'none', borderRadius: 8, cursor: 'pointer' }}
            >
              {saveMutation.isPending ? t('common.submitting') : editingId ? '保存修改' : '保存记录'}
            </button>
            <button
              type="button"
              onClick={() => setShowForm(false)}
              style={{ padding: '9px 18px', fontSize: 14, background: '#ffffff', color: 'var(--color-text-secondary)', border: '1px solid var(--color-border-medium)', borderRadius: 8, cursor: 'pointer' }}
            >
              {t('common.cancel')}
            </button>
          </div>
        </div>
      )}

      <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, overflow: 'hidden' }}>
        <div style={{ padding: '14px 18px', borderBottom: '1px solid var(--color-border-light)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <div style={{ position: 'relative' }}>
              <Search size={15} style={{ position: 'absolute', left: 10, top: 9, color: '#94a3b8' }} />
              <input
                value={searchInput}
                onChange={e => setSearchInput(e.target.value)}
                onKeyDown={e => { if (e.key === 'Enter') { setKeyword(searchInput.trim()); setPage(1); } }}
                placeholder="搜索记录内容，回车查询"
                style={{ padding: '7px 12px 7px 32px', borderRadius: 8, border: '1px solid var(--color-border-medium)', fontSize: 13, width: 220, outline: 'none' }}
              />
            </div>
            <button
              type="button"
              onClick={() => { setKeyword(searchInput.trim()); setPage(1); }}
              style={{ padding: '7px 14px', borderRadius: 8, border: 'none', background: '#eff6ff', color: '#1d4ed8', fontSize: 12.5, fontWeight: 500, cursor: 'pointer' }}
            >
              查询
            </button>
            {(keyword || sortBy !== '-created_at') && (
              <button
                type="button"
                onClick={() => { setSearchInput(''); setKeyword(''); setSortBy('-created_at'); setPage(1); }}
                style={{ padding: '7px 10px', borderRadius: 8, border: 'none', background: 'transparent', color: '#64748b', fontSize: 12.5, cursor: 'pointer' }}
              >
                重置
              </button>
            )}
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 12.5, color: '#64748b' }}>
            {hasBizStatusField && (
              <span style={{ padding: '3px 9px', borderRadius: 10, background: '#eff6ff', color: '#1d4ed8', fontSize: 11.5 }}>状态列支持审批自动回写</span>
            )}
            <button type="button" onClick={() => void queryClient.invalidateQueries({ queryKey: ['records', name] })} title="刷新列表" style={{ display: 'inline-flex', alignItems: 'center', border: 'none', background: 'none', color: '#64748b', cursor: 'pointer' }}>
              <RefreshCw size={14} style={{ animation: isFetching ? 'spin 1s linear infinite' : 'none' }} />
            </button>
            <span>共 {effectiveTotal} 条</span>
          </div>
        </div>

        {rawRecords.length === 0 ? (
          <div style={{ padding: '44px 20px', textAlign: 'center', color: 'var(--color-text-muted)', fontSize: 13.5 }}>
            {keyword ? '没有匹配当前搜索条件的记录' : t('collectionDetail.noRecords')}
            {!keyword && editableFields.length > 0 && (
              <div style={{ marginTop: 12 }}>
                <button type="button" onClick={openCreate} style={{ padding: '7px 16px', borderRadius: 8, border: '1px solid rgba(37,99,235,0.3)', background: '#eff6ff', color: '#1d4ed8', fontSize: 13, cursor: 'pointer' }}>
                  + 立即录入第一条数据
                </button>
              </div>
            )}
          </div>
        ) : (
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13.5 }}>
              <thead>
                <tr style={{ background: '#f8fafc' }}>
                  <th style={{ padding: '11px 14px', textAlign: 'left', fontWeight: 600, color: 'var(--color-text-secondary)', borderBottom: '1px solid var(--color-border-light)', whiteSpace: 'nowrap', width: 56 }}>序号</th>
                  {tableFields.map((f) => (
                    <th key={f.name} onClick={() => toggleSort(f.name)} title="点击切换排序" style={{ padding: '11px 14px', textAlign: 'left', fontWeight: 600, color: 'var(--color-text-secondary)', borderBottom: '1px solid var(--color-border-light)', whiteSpace: 'nowrap', cursor: 'pointer', userSelect: 'none' }}>
                      {f.label || f.name}
                      <ArrowUpDown size={11} style={{ marginLeft: 4, verticalAlign: -2, color: sortBy.includes(f.name) ? '#2563eb' : '#cbd5e1' }} />
                    </th>
                  ))}
                  <th style={{ padding: '11px 14px', textAlign: 'right', fontWeight: 600, color: 'var(--color-text-secondary)', borderBottom: '1px solid var(--color-border-light)', whiteSpace: 'nowrap' }}>操作</th>
                </tr>
              </thead>
              <tbody>
                {rawRecords.map((r, idx) => {
                  const isMine = r.created_by && user && String(r.created_by) === user.id;
                  const canModify = isAdmin || isMine || !r.created_by;
                  return (
                    <tr key={r.id} style={{ borderTop: '1px solid var(--color-border-light)' }}>
                      <td style={{ padding: '11px 14px', color: 'var(--color-text-muted)' }}>{(page - 1) * PAGE_SIZE + idx + 1}</td>
                      {tableFields.map((f) => (
                        <td key={f.name} style={{ padding: '11px 14px', color: 'var(--color-text-primary)', maxWidth: 260, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={String(r[f.name] ?? '')}>
                          {f.name === 'status' && r[f.name] ? (
                            <StatusBadge status={String(r[f.name])} />
                          ) : (
                            String(r[f.name] ?? '') || <span style={{ color: '#cbd5e1' }}>-</span>
                          )}
                        </td>
                      ))}
                      <td style={{ padding: '11px 14px', textAlign: 'right', whiteSpace: 'nowrap' }}>
                        {relatedTemplates.length > 0 && String(r.status ?? '') !== '审批中' && (
                          <button
                            type="button"
                            title="对该记录发起关联审批"
                            onClick={() => {
                              setSelectedTemplateId(relatedTemplates[0]?.id || '');
                              void submitToApproval(r.id);
                            }}
                            disabled={submittingApproval}
                            style={{ display: 'inline-flex', alignItems: 'center', gap: 3, marginRight: 6, padding: '4px 9px', borderRadius: 6, border: '1px solid #bfdbfe', background: '#eff6ff', color: '#1d4ed8', fontSize: 12, cursor: 'pointer' }}
                          >
                            <Send size={11} /> 送审
                          </button>
                        )}
                        {canModify && (
                          <>
                            <button
                              type="button"
                              onClick={() => openEdit(r)}
                              style={{ marginRight: 6, padding: '4px 10px', borderRadius: 6, border: '1px solid var(--color-border-medium)', background: '#fff', color: '#334155', fontSize: 12, cursor: 'pointer' }}
                            >
                              编辑
                            </button>
                            <button
                              type="button"
                              onClick={() => { if (window.confirm('确定删除这条记录吗？（可在回收站恢复）')) deleteMutation.mutate(r.id); }}
                              style={{ padding: '4px 8px', borderRadius: 6, border: '1px solid #fecaca', background: '#fff', color: '#dc2626', fontSize: 12, cursor: 'pointer' }}
                              title="删除记录"
                            >
                              <Trash2 size={12} style={{ verticalAlign: -2 }} />
                            </button>
                          </>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}

        {(rawRecords.length >= PAGE_SIZE || page > 1) && (
          <div style={{ display: 'flex', justifyContent: 'flex-end', alignItems: 'center', gap: 10, padding: '12px 18px', borderTop: '1px solid var(--color-border-light)', fontSize: 12.5, color: '#64748b' }}>
            <button
              type="button"
              disabled={page <= 1}
              onClick={() => setPage(p => Math.max(1, p - 1))}
              style={{ display: 'inline-flex', alignItems: 'center', gap: 2, padding: '5px 10px', borderRadius: 6, border: '1px solid var(--color-border-medium)', background: '#fff', cursor: page <= 1 ? 'not-allowed' : 'pointer', color: page <= 1 ? '#cbd5e1' : '#334155' }}
            >
              <ChevronLeft size={14} /> 上一页
            </button>
            <span>第 {page} 页{totalPages > 1 ? ` / 共 ${totalPages} 页` : ''}</span>
            <button
              type="button"
              disabled={!hasNext}
              onClick={() => setPage(p => p + 1)}
              style={{ display: 'inline-flex', alignItems: 'center', gap: 2, padding: '5px 10px', borderRadius: 6, border: '1px solid var(--color-border-medium)', background: '#fff', cursor: 'pointer' }}
            >
              下一页 <ChevronRight size={14} />
            </button>
          </div>
        )}
      </div>

      {isAdmin && (
        <div style={{ marginTop: 14, fontSize: 12, color: '#64748b', display: 'flex', gap: 16, flexWrap: 'wrap' }}>
          <span>管理员工具：<Link to={`/designer/forms/${meta.name}/new`} style={{ color: '#2563eb' }}><FileText size={11} style={{ verticalAlign: -1 }} /> 设计表单</Link></span>
          <span><Link to={`/designer/views/${meta.name}/new`} style={{ color: '#2563eb' }}><LayoutGrid size={11} style={{ verticalAlign: -1 }} /> 设计视图</Link></span>
          <span><Link to={`/designer/collections/${meta.name}/recycle`} style={{ color: '#2563eb' }}>回收站</Link></span>
        </div>
      )}
    </div>
  );
}

function StatusBadge({ status }: { status: string }) {
  const tone = status.includes('通过') || status.includes('完成')
    ? { bg: '#ecfdf5', fg: '#059669' }
    : status.includes('驳回') || status.includes('拒绝')
      ? { bg: '#fef2f2', fg: '#dc2626' }
      : status.includes('审批中') || status.includes('审核中')
        ? { bg: '#fffbeb', fg: '#d97706' }
        : { bg: '#f1f5f9', fg: '#475569' };
  return <span style={{ padding: '2px 9px', borderRadius: 10, fontSize: 12, background: tone.bg, color: tone.fg }}>{status}</span>;
}
