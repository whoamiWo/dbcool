import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { PlusCircle, FileText, CheckCircle2, Clock, Users as UsersIcon, Sparkles } from 'lucide-react';
import apiClient from '@/api/client';

export interface TemplateField {
  name: string;
  label: string;
  type?: string;
  required?: boolean;
  placeholder?: string;
  options?: string[];
}

export interface ApprovalTemplate {
  id: string;
  name: string;
  icon: string;
  category: string;
  approverType: string;
  bindCollection?: string | null;
  statusField?: string | null;
  approvalKind?: string | null;
  fields?: TemplateField[];
}

export interface ApprovalItem {
  id: string;
  templateId: string;
  templateName?: string;
  status: string;
  submittedAt: string;
  applicantName?: string;
  bizCollection?: string | null;
  bizRecordId?: string | null;
  formData?: Record<string, unknown>;
  taskId?: string;
}

interface AssigneeOption {
  id: string;
  name: string;
}

const STATUS_LABEL: Record<string, string> = {
  PENDING: '审批中',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  CANCELED: '已撤回',
};

type Tab = 'todo' | 'mine' | 'cc';

const inputSt: React.CSSProperties = {
  width: '100%', padding: '9px 12px', borderRadius: 8, border: '1px solid var(--color-border-medium)',
  background: '#ffffff', color: 'var(--color-text-primary)', fontSize: 13, boxSizing: 'border-box', outline: 'none',
};

/** 预置标准业务审批模板（含字段定义 + 绑定业务表） */
const BUILTIN_TEMPLATES = [
  {
    name: '请假申请', category: '人事行政', approvalKind: 'leave', levels: 1, approverType: 'MANAGER',
    bindCollection: 'leave_requests', statusField: 'status',
    fields: [
      { name: 'applicant', label: '申请人姓名', type: 'text', required: true },
      { name: 'leave_type', label: '请假类型', type: 'select', required: true, options: ['年假', '事假', '病假', '调休', '婚假', '产假'] },
      { name: 'start_date', label: '开始日期', type: 'date', required: true },
      { name: 'end_date', label: '结束日期', type: 'date', required: true },
      { name: 'days', label: '请假天数', type: 'number', required: true },
      { name: 'reason', label: '请假事由', type: 'textarea', required: true },
    ],
  },
  {
    name: '费用报销', category: '财务报销', approvalKind: 'expense', levels: 1, approverType: 'MANAGER',
    bindCollection: 'expense_claims', statusField: 'status',
    fields: [
      { name: 'applicant', label: '报销人', type: 'text', required: true },
      { name: 'category', label: '费用类别', type: 'select', required: true, options: ['差旅费', '办公采购', '招待费', '交通费', '其他'] },
      { name: 'amount', label: '报销金额(元)', type: 'number', required: true },
      { name: 'expense_date', label: '发生日期', type: 'date', required: true },
      { name: 'reason', label: '费用说明', type: 'textarea' },
    ],
  },
];

export function ApprovalCenterPage() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const [tab, setTab] = useState<Tab>('todo');
  const [templates, setTemplates] = useState<ApprovalTemplate[]>([]);
  const [items, setItems] = useState<ApprovalItem[]>([]);
  const [assignees, setAssignees] = useState<AssigneeOption[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [form, setForm] = useState<Record<string, string>>({});
  const [selectedTemplateId, setSelectedTemplateId] = useState('');
  const [ccUserIds, setCcUserIds] = useState<string[]>([]);
  const [assigneeId, setAssigneeId] = useState('');
  const [tpl, setTpl] = useState({ name: '', category: '', levels: 1, approverType: 'MANAGER', assignee: '' });
  const [tplMsg, setTplMsg] = useState<string | null>(null);
  const [initializing, setInitializing] = useState(false);

  const loadTemplates = useCallback(() => {
    apiClient.get<{ data: ApprovalTemplate[] }>('/approvals/templates')
      .then(r => setTemplates(r?.data ?? []))
      .catch(() => setTemplates([]));
  }, []);

  const loadAssignees = useCallback(() => {
    apiClient.get<{ data: AssigneeOption[] }>('/approvals/assignees')
      .then(r => setAssignees(r?.data ?? []))
      .catch(() => setAssignees([]));
  }, []);

  useEffect(loadTemplates, [loadTemplates]);
  useEffect(() => {
    const presetName = searchParams.get('template');
    const presetBind = searchParams.get('bind');
    if ((presetName || presetBind) && templates.length > 0) {
      const hit = (presetBind ? templates.find(t => t.bindCollection === presetBind) : undefined)
        || (presetName ? templates.find(t => t.name.includes(presetName) || presetName.includes(t.name)) : undefined);
      if (hit && selectedTemplateId !== hit.id) setSelectedTemplateId(hit.id);
    }
  }, [searchParams, templates, selectedTemplateId]);
  useEffect(loadAssignees, [loadAssignees]);
  useEffect(() => {
    let cancelled = false;
    apiClient.get<{ data: ApprovalItem[] }>(`/approvals/${tab}`)
      .then(r => { if (!cancelled) { setItems(r?.data ?? []); setError(null); } })
      .catch(e => { if (!cancelled) setError(e?.response?.data?.message ?? e?.message ?? '加载失败'); });
    return () => { cancelled = true; };
  }, [tab]);

  const currentTemplate = templates.find(t => t.id === selectedTemplateId);
  const templateFields: TemplateField[] = (currentTemplate?.fields?.length
    ? currentTemplate.fields
    : [
        { name: 'title', label: '审批标题', type: 'text', required: true, placeholder: '简要概括本次申请' },
        { name: 'reason', label: '申请事由', type: 'textarea', required: true, placeholder: '请详细说明申请原因' },
      ]);

  const onSelectTemplate = (id: string) => {
    setSelectedTemplateId(id);
    setForm({});
    setAssigneeId('');
  };

  const createTemplate = async (extra?: Partial<{ bindCollection: string; statusField: string; fields: TemplateField[]; approvalKind: string }>) => {
    setTplMsg(null);
    try {
      await apiClient.post('/approvals/templates/from-preset', {
        name: tpl.name || extra?.bindCollection || '审批模板',
        category: tpl.category || '通用审批',
        levels: Number(tpl.levels) || 1,
        approverType: tpl.approverType,
        assignee: tpl.approverType === 'MANAGER' ? null : (tpl.assignee || assigneeId || null),
        ...(extra?.bindCollection ? { bindCollection: extra.bindCollection } : {}),
        statusField: extra?.statusField || 'status',
        fields: extra?.fields || null,
        approvalKind: extra?.approvalKind || null,
      });
      if (!extra?.bindCollection) {
        setTpl({ name: '', category: '', levels: 1, approverType: 'MANAGER', assignee: '' });
        setTplMsg('模板已创建');
      }
      loadTemplates();
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } }; message?: string };
      const msg = err?.response?.data?.message ?? err?.message ?? '创建失败（需要管理员权限）';
      setTplMsg(msg);
      throw e;
    }
  };

  const initBuiltinTemplates = async () => {
    setInitializing(true);
    setNotice(null);
    try {
      const createdNames: string[] = [];
      const reusedNames: string[] = [];
      for (const bt of BUILTIN_TEMPLATES) {
        const existing = templates.find(t => t.bindCollection === bt.bindCollection);
        if (existing) {
          reusedNames.push(`「${existing.name}」`);
          continue;
        }
        try {
          await apiClient.post('/approvals/templates/from-preset', {
            name: bt.name, category: bt.category, levels: bt.levels, approverType: bt.approverType,
            bindCollection: bt.bindCollection, statusField: bt.statusField, fields: bt.fields, approvalKind: bt.approvalKind,
            assignee: null,
          });
          createdNames.push(`「${bt.name}」`);
        } catch (e) {
          const err = e as { response?: { data?: { message?: string } } };
          if (!/已存在|exist/i.test(err?.response?.data?.message || '')) throw e;
        }
      }
      loadTemplates();
      const parts: string[] = [];
      if (createdNames.length) parts.push(`已开通 ${createdNames.join('、')}`);
      if (reusedNames.length) parts.push(`复用已有绑定台账模板 ${reusedNames.join('、')}`);
      setNotice((parts.length ? parts.join('；') : '模板已就绪') + '。审批结果将自动回写业务台账。');
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } }; message?: string };
      setNotice('开通失败：' + (err?.response?.data?.message ?? err?.message ?? '请确认当前账号有管理员权限'));
    } finally {
      setInitializing(false);
    }
  };

  const submit = async () => {
    if (!selectedTemplateId) { setError('请先选择审批模板'); return; }
    for (const f of templateFields) {
      if (f.required && !String(form[f.name] ?? '').trim()) {
        setError(`请填写必填项：${f.label}`);
        return;
      }
    }
    if (currentTemplate?.approverType === 'USER' && !assigneeId) {
      setError('请选择具体审批人');
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const payloadForm: Record<string, unknown> = { ...form };
      // 若模板未自定义字段，保持 title 供列表展示
      if (!payloadForm.title) {
        payloadForm.title = currentTemplate
          ? `${currentTemplate.name} - ${Object.values(payloadForm).filter(Boolean)[0] ?? '申请'}`
          : '审批申请';
      }
      const { id: createdId } = await apiClient.post<{ data: { id: string } }>('/approvals', {
        templateId: selectedTemplateId,
        formData: payloadForm,
        ccUserIds,
      }).then(r => ({ id: (r?.data ?? r as unknown as { id: string }).id }));
      setForm({});
      setCcUserIds([]);
      setNotice('审批已提交！已通知审批人处理。');
      setTab('mine');
      if (createdId) navigate(`/approvals/${createdId}`);
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } }; message?: string };
      setError(err?.response?.data?.message ?? err?.message ?? '提交失败');
    } finally {
      setSubmitting(false);
    }
  };

  const renderField = (f: TemplateField) => {
    const val = form[f.name] ?? '';
    const set = (v: string) => setForm(prev => ({ ...prev, [f.name]: v }));
    return (
      <div key={f.name} style={{ marginBottom: 12 }}>
        <label style={{ display: 'block', fontSize: 12.5, fontWeight: 500, color: '#475569', marginBottom: 5 }}>
          {f.label} {f.required && <span style={{ color: '#dc2626' }}>*</span>}
        </label>
        {f.type === 'textarea' ? (
          <textarea rows={3} value={val} onChange={e => set(e.target.value)} placeholder={f.placeholder || `请输入${f.label}`} style={{ ...inputSt, resize: 'vertical' }} />
        ) : f.type === 'select' && f.options ? (
          <select value={val} onChange={e => set(e.target.value)} style={inputSt}>
            <option value="">请选择{f.label}</option>
            {f.options.map(o => <option key={o} value={o}>{o}</option>)}
          </select>
        ) : (
          <input
            type={f.type === 'number' ? 'number' : f.type === 'date' ? 'date' : 'text'}
            value={val}
            onChange={e => set(e.target.value)}
            placeholder={f.placeholder || `请输入${f.label}`}
            style={inputSt}
          />
        )}
      </div>
    );
  };

  return (
    <div style={{ maxWidth: 1220, margin: '0 auto' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', flexWrap: 'wrap', gap: 12, marginBottom: 18 }}>
        <div>
          <h1 style={{ fontSize: 22, fontWeight: 700, margin: 0, color: 'var(--color-text-primary)' }}>审批中心</h1>
          <p style={{ margin: '6px 0 0', fontSize: 13, color: 'var(--color-text-muted)' }}>发起申请自动通知审批人，审批结果实时回写业务台账并推送消息。</p>
        </div>
        <button
          type="button"
          onClick={() => document.getElementById('start-approval-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' })}
          style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '9px 16px', borderRadius: 8, border: 'none', background: '#2563eb', color: '#fff', fontSize: 13, fontWeight: 600, cursor: 'pointer' }}
        >
          <PlusCircle size={16} /> 发起新审批
        </button>
      </div>

      <div style={{ display: 'inline-flex', gap: 4, marginBottom: 18, background: '#ffffff', padding: 4, borderRadius: 10, border: '1px solid var(--color-border-light)' }}>
        {(['todo', 'mine', 'cc'] as Tab[]).map(t => (
          <button
            key={t}
            onClick={() => setTab(t)}
            style={{
              padding: '7px 18px', borderRadius: 8, fontSize: 13,
              fontWeight: tab === t ? 600 : 500, border: 'none',
              background: tab === t ? '#2563eb' : 'transparent',
              color: tab === t ? '#ffffff' : 'var(--color-text-secondary)', cursor: 'pointer',
            }}
          >
            {t === 'todo' ? '待我审批' : t === 'mine' ? '我发起的' : '抄送我的'}
          </button>
        ))}
      </div>

      {(error || notice) && (
        <div style={{
          padding: '10px 14px', borderRadius: 8, fontSize: 13, marginBottom: 14,
          background: error ? '#fef2f2' : '#ecfdf5', color: error ? '#dc2626' : '#059669',
        }}>
          {error || notice}
        </div>
      )}

      <div className="split-layout" style={{ display: 'flex', gap: 20, alignItems: 'flex-start', flexWrap: 'wrap' }}>
        <section className="split-main" style={{ flex: 1, minWidth: 280 }}>
          {items.length === 0 && (
            <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '46px 20px', textAlign: 'center' }}>
              <div style={{ color: '#94a3b8', marginBottom: 8 }}>
                {tab === 'todo' ? <CheckCircle2 size={36} style={{ color: '#10b981' }} /> : <FileText size={36} />}
              </div>
              <div style={{ fontSize: 14.5, fontWeight: 600, color: '#1e293b' }}>
                {tab === 'todo' ? '太棒了，当前没有待你处理的审批' : tab === 'mine' ? '你还没有发起过审批申请' : '暂无抄送给你的审批'}
              </div>
              <p style={{ fontSize: 13, color: '#64748b', margin: '6px 0 0' }}>
                {tab === 'todo' ? '有新的审批任务时，系统会通过通知中心提醒你。' : '点击右侧「发起审批」提交第一条业务申请。'}
              </p>
            </div>
          )}
          {items.map(it => {
            const title = (it.formData?.title as string) || (it.formData?.reason as string) || it.templateName || '审批申请';
            return (
              <Link key={it.id} to={`/approvals/${it.id}`} style={{ display: 'block', textDecoration: 'none', color: 'inherit' }}>
                <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '16px 18px', marginBottom: 12, transition: 'border-color .15s' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                    <strong style={{ fontSize: 15, color: '#1e293b' }}>{it.templateName || '审批单'}</strong>
                    <span style={{
                      fontSize: 12, fontWeight: 600, padding: '3px 10px', borderRadius: 12,
                      color: it.status === 'APPROVED' ? '#059669' : it.status === 'REJECTED' ? '#dc2626' : it.status === 'CANCELED' ? '#64748b' : '#d97706',
                      background: it.status === 'APPROVED' ? '#ecfdf5' : it.status === 'REJECTED' ? '#fef2f2' : '#fffbeb',
                    }}>
                      {STATUS_LABEL[it.status] ?? it.status}
                    </span>
                  </div>
                  <div style={{ fontSize: 13.5, color: '#334155', marginTop: 8 }}>{String(title).slice(0, 80)}</div>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 12, color: '#64748b', marginTop: 8 }}>
                    <span>{it.applicantName ? `申请人：${it.applicantName} · ` : ''}<Clock size={11} style={{ verticalAlign: -2 }} /> {new Date(it.submittedAt).toLocaleString('zh-CN')}</span>
                    {it.bizCollection && <span style={{ color: '#2563eb' }}>关联业务台账 →</span>}
                  </div>
                </div>
              </Link>
            );
          })}
        </section>

        <aside id="start-approval-panel" className="split-sidebar" style={{ width: 370, maxWidth: '100%', background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '20px 20px 22px', boxSizing: 'border-box' }}>
          <h3 style={{ fontSize: 15, fontWeight: 600, margin: '0 0 14px', color: 'var(--color-text-primary)' }}>发起审批</h3>

          <label style={{ display: 'block', fontSize: 12, color: 'var(--color-text-secondary)', marginBottom: 6 }}>选择审批类型</label>
          <select value={selectedTemplateId} onChange={e => onSelectTemplate(e.target.value)} style={{ ...inputSt, marginBottom: 14 }}>
            <option value="">请选择模板…</option>
            {templates.map(t => (
              <option key={t.id} value={t.id}>{t.name}{t.bindCollection ? '（自动同步台账）' : ''}</option>
            ))}
          </select>

          {selectedTemplateId ? (
            <>
              {templateFields.map(renderField)}

              {currentTemplate?.approverType === 'USER' && (
                <div style={{ marginBottom: 12 }}>
                  <label style={{ display: 'block', fontSize: 12, color: '#475569', marginBottom: 5 }}>指定审批人 <span style={{ color: '#dc2626' }}>*</span></label>
                  <select value={assigneeId} onChange={e => setAssigneeId(e.target.value)} style={inputSt}>
                    <option value="">请选择审批人</option>
                    {assignees.map(a => <option key={a.id} value={a.id}>{a.name}</option>)}
                  </select>
                </div>
              )}

              <div style={{ marginBottom: 14 }}>
                <label style={{ display: 'block', fontSize: 12, color: '#475569', marginBottom: 5 }}>抄送人（可选，多选）</label>
                <div style={{ maxHeight: 120, overflowY: 'auto', border: '1px solid var(--color-border-medium)', borderRadius: 8, padding: 6 }}>
                  {assignees.map(a => (
                    <label key={a.id} style={{ display: 'flex', alignItems: 'center', gap: 6, padding: '4px 6px', fontSize: 12.5, cursor: 'pointer' }}>
                      <input
                        type="checkbox"
                        checked={ccUserIds.includes(a.id)}
                        onChange={e => setCcUserIds(prev => e.target.checked ? [...prev, a.id] : prev.filter(x => x !== a.id))}
                      />
                      {a.name}
                    </label>
                  ))}
                  {assignees.length === 0 && <div style={{ fontSize: 12, color: '#94a3b8', padding: 6 }}>暂无其他成员</div>}
                </div>
              </div>

              <button
                onClick={submit}
                disabled={submitting}
                style={{ width: '100%', padding: '10px 16px', borderRadius: 8, border: 'none', background: submitting ? '#93c5fd' : '#2563eb', color: '#ffffff', fontSize: 14, fontWeight: 600, cursor: submitting ? 'not-allowed' : 'pointer' }}
              >
                {submitting ? '提交中…' : '提交审批'}
              </button>
            </>
          ) : (
            <div style={{ padding: '16px 14px', borderRadius: 8, background: '#f8fafc', fontSize: 12.5, color: '#64748b', lineHeight: 1.7 }}>
              {templates.length > 0
                ? '选择上方审批模板后，将展示对应的业务申请表单。'
                : '暂未开通审批模板。管理员可在下方一键开通标准模板。'}
            </div>
          )}

          <details style={{ marginTop: 20, borderTop: '1px solid var(--color-border-light)', paddingTop: 14 }}>
            <summary style={{ cursor: 'pointer', fontSize: 13, color: '#475569', fontWeight: 500 }}>模板配置（管理员）</summary>
            <div style={{ marginTop: 12 }}>
              <div style={{ background: '#f0f7ff', border: '1px solid #bfdbfe', borderRadius: 10, padding: 12, marginBottom: 14 }}>
                <div style={{ fontSize: 12.5, fontWeight: 600, color: '#1e40af', marginBottom: 6, display: 'flex', alignItems: 'center', gap: 5 }}>
                  <Sparkles size={14} /> 一键开通企业标准审批模板
                </div>
                <p style={{ fontSize: 11.5, color: '#475569', margin: '0 0 10px', lineHeight: 1.55 }}>
                  开通「请假申请（绑定请假台账，直属上级审批）」和「费用报销（绑定报销台账）」，审批通过后自动回写业务表状态。
                </p>
                <button
                  type="button"
                  onClick={initBuiltinTemplates}
                  disabled={initializing}
                  style={{ width: '100%', padding: '8px 12px', borderRadius: 8, border: 'none', background: '#2563eb', color: '#fff', fontSize: 12.5, fontWeight: 600, cursor: 'pointer' }}
                >
                  {initializing ? '开通中…' : '一键开通标准审批模板'}
                </button>
              </div>

              <div style={{ fontSize: 12.5, fontWeight: 600, color: '#334155', marginBottom: 8 }}>自定义审批模板</div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                <input placeholder="模板名称，如「出差申请」" value={tpl.name} onChange={e => setTpl({ ...tpl, name: e.target.value })} style={inputSt} />
                <input placeholder="分类（可选）" value={tpl.category} onChange={e => setTpl({ ...tpl, category: e.target.value })} style={inputSt} />
                <select value={tpl.approverType} onChange={e => setTpl({ ...tpl, approverType: e.target.value })} style={inputSt}>
                  <option value="MANAGER">直属上级审批</option>
                  <option value="USER">指定人审批</option>
                </select>
                {tpl.approverType === 'USER' && (
                  <select value={tpl.assignee} onChange={e => setTpl({ ...tpl, assignee: e.target.value })} style={inputSt}>
                    <option value="">选择固定审批人</option>
                    {assignees.map(a => <option key={a.id} value={a.id}>{a.name}</option>)}
                  </select>
                )}
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12, color: '#475569' }}>
                  <UsersIcon size={14} /> 审批级数
                  <input type="number" min={1} max={3} value={tpl.levels} onChange={e => setTpl({ ...tpl, levels: Number(e.target.value) })} style={{ ...inputSt, width: 80 }} />
                </div>
                <button
                  type="button"
                  onClick={() => createTemplate().catch(() => {})}
                  style={{ padding: '9px 14px', borderRadius: 8, border: '1px solid rgba(37,99,235,0.3)', background: tpl.name ? '#2563eb' : '#e2e8f0', color: tpl.name ? '#fff' : '#64748b', fontSize: 13, cursor: 'pointer' }}
                >
                  创建模板
                </button>
                {tplMsg && <div style={{ fontSize: 12, color: tplMsg.includes('失败') || tplMsg.includes('权限') ? '#dc2626' : '#059669' }}>{tplMsg}</div>}
              </div>
            </div>
          </details>
        </aside>
      </div>
    </div>
  );
}
