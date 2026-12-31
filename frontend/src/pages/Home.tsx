import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  Bell,
  CheckSquare,
  Workflow,
  Table2,
  ArrowRight,
  BookOpen,
  Users,
  MessageCircle,
  FolderKanban,
  Bot,
  Plus,
  Sparkles,
  ClipboardList,
} from 'lucide-react';
import apiClient from '@/api/client';
import { useAuthStore } from '@/stores/auth';
import type { CollectionMeta } from '@/types/collection';

interface MessagePreview { id: string; title: string; body?: string; deeplink?: string | null; type?: string; is_read: boolean; created_at: string; }
interface TaskPreview { id: string; workflow_title: string; node_id: string; status: string; instance_id: string; created_at: string; }
interface InstancePreview { id: string; workflow_title: string; status: string; started_at: string; }
interface AuditPreview { id: string; action: string; resource: string; resource_id: string | null; username: string | null; created_at: string; }
interface ApiEnvelope<T> { code: number; message: string; data: T; }

const APP_COLORS = [
  { bg: '#eff6ff', fg: '#2563eb' },
  { bg: '#f0fdf4', fg: '#059669' },
  { bg: '#fff7ed', fg: '#ea580c' },
  { bg: '#f5f3ff', fg: '#7c3aed' },
  { bg: '#fdf2f8', fg: '#db2777' },
  { bg: '#ecfeff', fg: '#0891b2' },
];

function toCollectionList(r: unknown): CollectionMeta[] {
  const raw = Array.isArray(r) ? r : ((r as { data?: CollectionMeta[] })?.data ?? []);
  return raw.map((c) => {
    let fields = c.fields;
    if (!fields && typeof c.fields_json === 'string') {
      try { fields = JSON.parse(c.fields_json); } catch { fields = []; }
    }
    return { ...c, fields: fields ?? [] };
  });
}

/** 管理员主动触发的演示数据；不属于生产业务数据，正式试点前应清理。 */
const SAMPLE_APPS: {
  name: string; title: string; description: string; iconBg: string; iconFg: string;
  fields: { name: string; type: string; label: string; required?: boolean; options?: Record<string, unknown> }[];
  records: Record<string, unknown>[];
}[] = [
  {
    name: 'leave_requests',
    title: '请假管理',
    description: '员工请假申请与审批台账',
    iconBg: '#eff6ff', iconFg: '#2563eb',
    fields: [
      { name: 'applicant', type: 'text', label: '申请人', required: true },
      { name: 'leave_type', type: 'text', label: '请假类型', required: true },
      { name: 'start_date', type: 'date', label: '开始日期', required: true },
      { name: 'end_date', type: 'date', label: '结束日期', required: true },
      { name: 'days', type: 'number', label: '请假天数', required: true },
      { name: 'status', type: 'text', label: '审批状态' },
      { name: 'reason', type: 'text', label: '请假事由' },
    ],
    records: [
      { applicant: '[演示] 张伟', leave_type: '年假', start_date: '2027-01-05', end_date: '2027-01-07', days: 3, status: '审批中', reason: '[演示] 春节返乡探亲' },
      { applicant: '[演示] 李娜', leave_type: '事假', start_date: '2027-01-04', end_date: '2027-01-04', days: 1, status: '已通过', reason: '[演示] 家中有事需处理' },
      { applicant: '[演示] 王强', leave_type: '病假', start_date: '2026-12-28', end_date: '2026-12-29', days: 2, status: '已通过', reason: '[演示] 身体不适就医' },
    ],
  },
  {
    name: 'customer_leads',
    title: '客户跟进',
    description: '潜在客户线索与跟进记录',
    iconBg: '#f0fdf4', iconFg: '#059669',
    fields: [
      { name: 'company', type: 'text', label: '客户名称', required: true },
      { name: 'contact_person', type: 'text', label: '联系人', required: true },
      { name: 'phone', type: 'phone', label: '联系电话' },
      { name: 'stage', type: 'text', label: '跟进阶段' },
      { name: 'amount', type: 'number', label: '预计金额(元)' },
      { name: 'owner', type: 'text', label: '负责人' },
    ],
    records: [
      { company: '[演示] 华远制造有限公司', contact_person: '陈经理', phone: '13800138001', stage: '商务洽谈', amount: 120000, owner: '刘洋' },
      { company: '[演示] 星辰贸易有限公司', contact_person: '周总', phone: '13900139002', stage: '初步接触', amount: 80000, owner: '刘洋' },
      { company: '[演示] 中科软件研究院', contact_person: '吴主任', phone: '13700137003', stage: '已成交', amount: 260000, owner: '赵敏' },
    ],
  },
  {
    name: 'expense_claims',
    title: '费用报销',
    description: '差旅、采购等费用报销登记',
    iconBg: '#fff7ed', iconFg: '#ea580c',
    fields: [
      { name: 'applicant', type: 'text', label: '报销人', required: true },
      { name: 'category', type: 'text', label: '费用类别', required: true },
      { name: 'amount', type: 'number', label: '报销金额(元)', required: true },
      { name: 'expense_date', type: 'date', label: '发生日期' },
      { name: 'status', type: 'text', label: '报销状态' },
    ],
    records: [
      { applicant: '[演示] 陈静', category: '差旅费', amount: 3680, expense_date: '2026-12-26', status: '待审核' },
      { applicant: '[演示] 杨帆', category: '办公采购', amount: 1250, expense_date: '2026-12-27', status: '已报销' },
    ],
  },
];

export function HomePage() {
  const { user } = useAuthStore();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const roles = user?.roles ?? [];
  const isAdmin = roles.some(r => /admin/i.test(r));
  const [seeding, setSeeding] = useState(false);
  const [seedMsg, setSeedMsg] = useState<string | null>(null);

  const createSampleApps = async () => {
    setSeeding(true);
    setSeedMsg(null);
    try {
      for (const app of SAMPLE_APPS) {
        try {
          await apiClient.post('/collections', {
            name: app.name,
            title: app.title,
            description: app.description,
            fields: app.fields,
          });
          for (const rec of app.records) {
            try { await apiClient.post(`/collections/${app.name}/records`, rec); } catch { /* 示例数据写入失败不阻断 */ }
          }
        } catch (e: unknown) {
          const msg = (e as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
            ?? (e as Error)?.message ?? '';
          // 表已存在时跳过建表继续
          if (!/已存在|exist|duplicate/i.test(msg)) throw e;
        }
      }
      await qc.invalidateQueries({ queryKey: ['collections'] });
      qc.invalidateQueries({ queryKey: ['collections', 'sidebar'] });
      setSeedMsg('已生成 3 个示例应用，点击上方图标即可开始录入数据！');
    } catch (e: unknown) {
      setSeedMsg('生成失败：' + ((e as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message ?? (e as Error)?.message ?? '请稍后重试'));
    } finally {
      setSeeding(false);
    }
  };

  const colsQuery = useQuery({
    queryKey: ['collections'],
    queryFn: () => apiClient.get<ApiEnvelope<CollectionMeta[]>>('/collections'),
  });
  const unreadQuery = useQuery({
    queryKey: ['messages', 'unread'],
    queryFn: () => apiClient.get<ApiEnvelope<{ unread_count: number; messages: MessagePreview[] }>>('/messages?limit=5&unreadOnly=true'),
  });
  const tasksQuery = useQuery({
    queryKey: ['my-tasks'],
    queryFn: () => apiClient.get<ApiEnvelope<TaskPreview[]>>('/workflows/tasks/my'),
  });
  const instancesQuery = useQuery({
    queryKey: isAdmin ? ['wf-instances'] : ['approvals-mine-summary'],
    queryFn: async () => {
      if (isAdmin) return apiClient.get<ApiEnvelope<InstancePreview[]>>('/workflows/instances');
      const r = await apiClient.get<{ data: { id: string; templateName?: string; status: string; submittedAt: string }[] }>('/approvals/mine');
      const list = (r?.data ?? []).map(a => ({
        id: a.id, workflow_title: a.templateName || '审批申请',
        status: a.status === 'PENDING' ? 'RUNNING' : a.status === 'APPROVED' ? 'COMPLETED' : 'FAILED',
        started_at: a.submittedAt,
      }));
      return { code: 0, message: 'success', data: list } as ApiEnvelope<InstancePreview[]>;
    },
  });

  const pendingTasks = (tasksQuery.data?.data ?? []).filter((t) => t.status === 'PENDING');
  const runningInstances = (instancesQuery.data?.data ?? []).filter((i) => i.status === 'RUNNING' || i.status === 'PENDING');
  const collections = toCollectionList(colsQuery.data).filter(c => !/^smoke/i.test(c.name));
  const unreadCount = unreadQuery.data?.data?.unread_count;
  const displayName = (user as { display_name?: string } | null)?.display_name ?? user?.username ?? t('home.guest');

  return (
    <div style={{ maxWidth: 1200, margin: '0 auto' }}>
      {/* 欢迎横幅 */}
      <div
        style={{
          background: 'linear-gradient(120deg, #ffffff 0%, #f0f6ff 100%)',
          border: '1px solid rgba(37, 99, 235, 0.12)',
          borderRadius: 14,
          padding: '24px 28px',
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 16,
          marginBottom: 20,
        }}
      >
        <div>
          <h1 style={{ margin: 0, fontSize: 24, fontWeight: 700, color: 'var(--color-text-primary)' }}>
            👋 {t('home.welcome')},{displayName}
          </h1>
          <p style={{ margin: '8px 0 0', fontSize: 14, color: 'var(--color-text-secondary)' }}>
            {pendingTasks.length > 0
              ? `今天有 ${pendingTasks.length} 项审批等你处理${unreadCount ? `，${unreadCount} 条新消息未读` : ''}。`
              : '当前没有积压的待办审批，可以从常用应用开始今天的工作。'}
          </p>
        </div>
        <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
          <button
            type="button"
            onClick={() => navigate('/approvals')}
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              padding: '9px 16px',
              borderRadius: 8,
              border: 'none',
              background: 'var(--color-primary-500)',
              color: '#ffffff',
              fontSize: 13,
              fontWeight: 600,
              cursor: 'pointer',
            }}
          >
            <CheckSquare size={16} /> 处理审批
          </button>
          <button
            type="button"
            onClick={() => navigate(isAdmin ? '/designer/schemas/new' : '/designer/schemas')}
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              padding: '9px 16px',
              borderRadius: 8,
              border: '1px solid var(--color-border-medium)',
              background: '#ffffff',
              color: 'var(--color-text-primary)',
              fontSize: 13,
              fontWeight: 500,
              cursor: 'pointer',
            }}
          >
            <Plus size={16} /> {isAdmin ? '新建应用' : '浏览全部应用'}
          </button>
        </div>
      </div>

      {/* 核心事务概览 */}
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(210px, 1fr))', gap: 16 }}>
        <SummaryCard
          icon={CheckSquare}
          tone={{ bg: '#fff7ed', fg: '#d97706' }}
          label={t('home.pendingApprovals')}
          value={tasksQuery.data ? pendingTasks.length : undefined}
          link="/approvals"
          hint="点击进入审批中心处理"
        />
        <SummaryCard
          icon={Bell}
          tone={{ bg: '#eff6ff', fg: '#2563eb' }}
          label={t('home.unreadMessages')}
          value={unreadCount}
          link="/messages"
          hint="查看系统与个人消息"
        />
        <SummaryCard
          icon={Workflow}
          tone={{ bg: '#f0fdf4', fg: '#059669' }}
          label={isAdmin ? t('home.runningWorkflows') : '进行中的申请'}
          value={instancesQuery.data ? runningInstances.length : undefined}
          link={isAdmin ? '/designer/instances' : '/approvals'}
          hint={isAdmin ? '查看正在流转的流程' : '跟踪我提交的审批进度'}
        />
        <SummaryCard
          icon={Table2}
          tone={{ bg: '#f5f3ff', fg: '#7c3aed' }}
          label="业务数据表"
          value={colsQuery.data ? collections.length : undefined}
          link="/designer/schemas"
          hint="全部业务应用与表单"
        />
      </div>

      {/* 快捷发起 */}
      <section style={{ marginTop: 20, background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '14px 20px' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 12 }}>
          <div>
            <h2 style={{ margin: 0, fontSize: 15, fontWeight: 600, color: 'var(--color-text-primary)' }}>快捷发起</h2>
            <p style={{ margin: '3px 0 0', fontSize: 12.5, color: 'var(--color-text-muted)' }}>常用办公申请一键直达，审批通过自动同步业务台账</p>
          </div>
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
            <button type="button" onClick={() => navigate('/approvals?bind=leave_requests')} style={{ padding: '8px 15px', borderRadius: 8, border: '1px solid #bfdbfe', background: '#eff6ff', color: '#1d4ed8', fontSize: 13, fontWeight: 500, cursor: 'pointer' }}>🌴 请假申请</button>
            <button type="button" onClick={() => navigate('/approvals?bind=expense_claims')} style={{ padding: '8px 15px', borderRadius: 8, border: '1px solid #fde68a', background: '#fffbeb', color: '#b45309', fontSize: 13, fontWeight: 500, cursor: 'pointer' }}>💰 费用报销</button>
            <button type="button" onClick={() => navigate('/approvals?new=1')} style={{ padding: '8px 15px', borderRadius: 8, border: '1px solid var(--color-border-medium)', background: '#ffffff', color: '#334155', fontSize: 13, fontWeight: 500, cursor: 'pointer' }}>+ 更多审批</button>
            <button type="button" onClick={() => navigate('/directory')} style={{ padding: '8px 15px', borderRadius: 8, border: '1px solid var(--color-border-medium)', background: '#ffffff', color: '#334155', fontSize: 13, fontWeight: 500, cursor: 'pointer' }}>👥 找同事</button>
          </div>
        </div>
      </section>

      {/* 常用应用 */}
      <section style={{ marginTop: 24, background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: 20 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 16 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Sparkles size={18} color="#2563eb" />
            <h2 style={{ margin: 0, fontSize: 16, fontWeight: 600, color: 'var(--color-text-primary)' }}>常用应用</h2>
            <Link to="/apps" style={{ marginLeft: 'auto', fontSize: 12.5, color: 'var(--color-primary-500)', textDecoration: 'none' }}>全部业务应用 →</Link>
            <span style={{ fontSize: 12, color: 'var(--color-text-muted)' }}>点击即可进入对应业务表单录入或查询数据</span>
          </div>
          <Link to="/designer/schemas" style={{ fontSize: 13, color: 'var(--color-primary-500)', textDecoration: 'none', display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            全部应用 <ArrowRight size={14} />
          </Link>
        </div>

        {seedMsg && (
          <div
            style={{
              marginBottom: 14,
              padding: '9px 14px',
              borderRadius: 8,
              fontSize: 13,
              background: seedMsg.startsWith('生成失败') ? '#fef2f2' : '#ecfdf5',
              color: seedMsg.startsWith('生成失败') ? '#dc2626' : '#059669',
            }}
          >
            {seedMsg}
          </div>
        )}

        {colsQuery.isLoading ? (
          <div style={{ padding: '20px 0', color: 'var(--color-text-muted)', fontSize: 13 }}>{t('home.loading')}</div>
        ) : collections.length === 0 ? (
          <div
            style={{
              background: '#f8fafc',
              border: '1px dashed rgba(37, 99, 235, 0.28)',
              borderRadius: 12,
              padding: '30px 24px',
              textAlign: 'center',
            }}
          >
            <div style={{ width: 52, height: 52, borderRadius: 14, background: '#eff6ff', color: '#2563eb', display: 'inline-flex', alignItems: 'center', justifyContent: 'center', marginBottom: 12 }}>
              <Table2 size={26} />
            </div>
            <p style={{ margin: 0, fontSize: 15, fontWeight: 600, color: 'var(--color-text-primary)' }}>从这里开始你的第一个业务应用</p>
            <p style={{ margin: '6px auto 20px', maxWidth: 520, fontSize: 13, color: 'var(--color-text-muted)', lineHeight: 1.6 }}>
              {isAdmin
                ? '一键生成「请假管理、客户跟进、费用报销」3 个常用示例应用（含真实字段和示例数据），立即体验在线填表和查询。'
                : '请联系管理员为你开通业务应用，或先浏览表单模板。'}
            </p>
            {isAdmin && (
              <div style={{ display: 'flex', justifyContent: 'center', gap: 10, flexWrap: 'wrap' }}>
                <button
                  type="button"
                  disabled={seeding}
                  onClick={createSampleApps}
                  style={{
                    padding: '9px 20px',
                    borderRadius: 8,
                    border: 'none',
                    background: 'var(--color-primary-500)',
                    color: '#ffffff',
                    fontSize: 13.5,
                    fontWeight: 600,
                    cursor: seeding ? 'wait' : 'pointer',
                    opacity: seeding ? 0.7 : 1,
                  }}
                >
                  {seeding ? '正在生成示例应用…' : '✨ 一键生成示例应用'}
                </button>
                <button
                  type="button"
                  onClick={() => navigate('/designer/schemas/new')}
                  style={{
                    padding: '9px 20px',
                    borderRadius: 8,
                    border: '1px solid var(--color-border-medium)',
                    background: '#ffffff',
                    color: 'var(--color-text-primary)',
                    fontSize: 13.5,
                    cursor: 'pointer',
                  }}
                >
                  手动设计数据表
                </button>
              </div>
            )}
          </div>
        ) : (
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(210px, 1fr))', gap: 12 }}>
            {collections.slice(0, 8).map((c, idx) => {
              const tone = APP_COLORS[idx % APP_COLORS.length];
              return (
                <Link
                  key={c.id || c.name}
                  to={`/designer/collections/${c.name}`}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 12,
                    padding: '14px 14px',
                    borderRadius: 10,
                    border: '1px solid var(--color-border-light)',
                    background: '#ffffff',
                    textDecoration: 'none',
                    color: 'var(--color-text-primary)',
                    transition: 'all 150ms ease',
                  }}
                  onMouseEnter={(e) => {
                    e.currentTarget.style.borderColor = 'rgba(37, 99, 235, 0.4)';
                    e.currentTarget.style.boxShadow = '0 4px 12px rgba(37, 99, 235, 0.08)';
                  }}
                  onMouseLeave={(e) => {
                    e.currentTarget.style.borderColor = 'var(--color-border-light)';
                    e.currentTarget.style.boxShadow = 'none';
                  }}
                >
                  <span
                    style={{
                      width: 42,
                      height: 42,
                      borderRadius: 10,
                      background: tone.bg,
                      color: tone.fg,
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      flexShrink: 0,
                    }}
                  >
                    <ClipboardList size={20} />
                  </span>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontSize: 14, fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {c.title || c.name}
                    </div>
                    <div style={{ fontSize: 11, color: 'var(--color-text-muted)', marginTop: 2, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {c.description ? c.description.slice(0, 12) : `${c.fields?.length || 0} 个字段`} · 打开 →
                    </div>
                  </div>
                </Link>
              );
            })}
            {isAdmin && collections.length < 8 && (
              <button
                type="button"
                onClick={() => navigate('/designer/schemas/new')}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: 6,
                  minHeight: 72,
                  padding: '14px',
                  borderRadius: 10,
                  border: '1px dashed rgba(37, 99, 235, 0.35)',
                  background: '#f8fafc',
                  color: 'var(--color-primary-600)',
                  fontSize: 13,
                  fontWeight: 500,
                  cursor: 'pointer',
                }}
              >
                <Plus size={16} /> 新建业务应用
              </button>
            )}
          </div>
        )}
      </section>

      {/* 待办与消息列表 */}
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(320px, 1fr))', gap: 16, marginTop: 20 }}>
        <Panel title="待我审批" count={pendingTasks.length} link="/approvals" linkText="进入审批中心">
          {tasksQuery.isLoading && <Empty text={t('home.loading')} />}
          {!tasksQuery.isLoading && pendingTasks.length === 0 && <Empty text="太棒了，当前没有待处理的审批 🎉" />}
          {pendingTasks.slice(0, 5).map((task) => (
            <Link key={task.id} to={`/approvals`} style={itemLink}>
              <span style={{ fontWeight: 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{task.workflow_title}</span>
              <span style={{ fontSize: 12, color: '#d97706', background: '#fffbeb', padding: '2px 8px', borderRadius: 4 }}>待处理</span>
              <span style={{ color: 'var(--color-text-muted)', fontSize: 12 }}>{formatTime(task.created_at)}</span>
            </Link>
          ))}
        </Panel>

        <Panel title="未读消息" count={unreadCount} link="/messages" linkText="查看全部消息">
          {unreadQuery.isLoading && <Empty text={t('home.loading')} />}
          {!unreadQuery.isLoading && (unreadQuery.data?.data?.messages ?? []).length === 0 && <Empty text="暂无未读消息" />}
          {(unreadQuery.data?.data?.messages ?? []).map((m) => (
            <Link key={m.id} to={m.deeplink && m.deeplink.startsWith('/') ? m.deeplink : '/messages'} style={{ ...itemLink, gridTemplateColumns: '1fr auto' }}>
              <span style={{ minWidth: 0 }}>
                <span style={{ display: 'block', fontWeight: 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{m.title}</span>
                {m.body && <span style={{ display: 'block', fontSize: 11.5, color: 'var(--color-text-muted)', marginTop: 2, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{m.body}</span>}
              </span>
              <span style={{ color: 'var(--color-text-muted)', fontSize: 12 }}>{formatTime(m.created_at)}</span>
            </Link>
          ))}
        </Panel>
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(320px, 1fr))', gap: 16, marginTop: 20 }}>
        {isAdmin ? (
          <AuditWidget />
        ) : (
          <QuickEntries />
        )}
        <Panel title={isAdmin ? '进行中的流程' : '我发起的审批'} count={runningInstances.length} link={isAdmin ? '/designer/instances' : '/approvals'} linkText={isAdmin ? '查看流程实例' : '进入审批中心'}>
          {instancesQuery.isLoading && <Empty text={t('home.loading')} />}
          {!instancesQuery.isLoading && runningInstances.length === 0 && <Empty text={isAdmin ? '暂无正在运行的流程实例' : '暂无进行中的申请，点下方「请假申请」发起第一条'} />}
          {runningInstances.slice(0, 5).map((inst) => (
            <Link key={inst.id} to={isAdmin ? `/designer/instances/${inst.id}` : `/approvals/${inst.id}`} style={{ ...itemLink, gridTemplateColumns: '1fr auto auto' }}>
              <span style={{ fontWeight: 500, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{inst.workflow_title}</span>
              <span style={{ fontSize: 12, color: 'var(--color-primary-500)' }}>{isAdmin ? '流转中' : '审批中'}</span>
              <span style={{ color: 'var(--color-text-muted)', fontSize: 12 }}>{formatTime(inst.started_at)}</span>
            </Link>
          ))}
        </Panel>
      </div>
    </div>
  );
}

function formatTime(s?: string) {
  if (!s) return '';
  const d = new Date(s);
  if (Number.isNaN(d.getTime())) return s.slice(0, 16);
  return d.toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false });
}

function SummaryCard({ icon: Icon, tone, label, value, link, hint }: {
  icon: typeof Bell;
  tone: { bg: string; fg: string };
  label: string;
  value: number | undefined;
  link: string;
  hint: string;
}) {
  return (
    <Link
      to={link}
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: 14,
        padding: 18,
        background: '#ffffff',
        borderRadius: 12,
        border: '1px solid var(--color-border-light)',
        boxShadow: '0 1px 3px rgba(15,23,42,0.03)',
        textDecoration: 'none',
        color: 'var(--color-text-primary)',
        transition: 'box-shadow 150ms ease, transform 150ms ease',
      }}
      onMouseEnter={(e) => { e.currentTarget.style.boxShadow = '0 6px 16px rgba(15,23,42,0.08)'; }}
      onMouseLeave={(e) => { e.currentTarget.style.boxShadow = '0 1px 3px rgba(15,23,42,0.03)'; }}
    >
      <span style={{ width: 46, height: 46, borderRadius: 12, background: tone.bg, color: tone.fg, display: 'inline-flex', alignItems: 'center', justifyContent: 'center', flexShrink: 0 }}>
        <Icon size={22} />
      </span>
      <div style={{ minWidth: 0 }}>
        <div style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>{label}</div>
        <div style={{ fontSize: value === undefined ? 13 : 26, fontWeight: 700, color: value === undefined ? 'var(--color-text-muted)' : 'var(--color-text-primary)', lineHeight: 1.25, marginTop: 2 }}>
          {value === undefined ? '加载中…' : value}
        </div>
        <div style={{ fontSize: 11, color: 'var(--color-text-muted)', marginTop: 2 }}>{hint}</div>
      </div>
    </Link>
  );
}

function Panel({ title, count, link, linkText, children }: {
  title: string; count?: number; link: string; linkText: string; children: React.ReactNode;
}) {
  return (
    <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '16px 18px' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
        <h3 style={{ margin: 0, fontSize: 15, fontWeight: 600, color: 'var(--color-text-primary)', display: 'flex', alignItems: 'center', gap: 8 }}>
          {title}
          {count !== undefined && (
            <span style={{ fontSize: 11, fontWeight: 600, background: '#f1f5f9', color: 'var(--color-text-secondary)', padding: '1px 7px', borderRadius: 10 }}>
              {count}
            </span>
          )}
        </h3>
        <Link to={link} style={{ fontSize: 12, color: 'var(--color-primary-500)' }}>{linkText} →</Link>
      </div>
      <div>{children}</div>
    </div>
  );
}

function Empty({ text }: { text: string }) {
  return <div style={{ padding: '20px 8px', textAlign: 'center', color: 'var(--color-text-muted)', fontSize: 13 }}>{text}</div>;
}

const itemLink: React.CSSProperties = {
  display: 'grid',
  gridTemplateColumns: '1fr auto auto',
  gap: 10,
  alignItems: 'center',
  padding: '10px 8px',
  borderBottom: '1px solid var(--color-border-light)',
  color: 'var(--color-text-primary)',
  textDecoration: 'none',
  fontSize: 13,
  borderRadius: 6,
};

function QuickEntries() {
  const entries = [
    { label: '知识库文档', path: '/wiki/kb', icon: BookOpen, color: '#2563eb', bg: '#eff6ff' },
    { label: '项目协作', path: '/projects', icon: FolderKanban, color: '#059669', bg: '#f0fdf4' },
    { label: '同事通讯录', path: '/directory', icon: Users, color: '#d97706', bg: '#fff7ed' },
    { label: '即时消息', path: '/im', icon: MessageCircle, color: '#7c3aed', bg: '#f5f3ff' },
    { label: 'AI 助手', path: '/agent', icon: Bot, color: '#0891b2', bg: '#ecfeff' },
  ];
  return (
    <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '16px 18px' }}>
      <h3 style={{ margin: '0 0 12px', fontSize: 15, fontWeight: 600, color: 'var(--color-text-primary)' }}>快捷入口</h3>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(120px, 1fr))', gap: 8 }}>
        {entries.map((e) => {
          const Icon = e.icon;
          return (
            <Link
              key={e.path}
              to={e.path}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: 8,
                padding: '10px 12px',
                borderRadius: 8,
                background: '#f8fafc',
                color: 'var(--color-text-primary)',
                textDecoration: 'none',
                fontSize: 13,
              }}
            >
              <span style={{ width: 28, height: 28, borderRadius: 7, background: e.bg, color: e.color, display: 'inline-flex', alignItems: 'center', justifyContent: 'center' }}>
                <Icon size={15} />
              </span>
              {e.label}
            </Link>
          );
        })}
      </div>
    </div>
  );
}

function AuditWidget() {
  const { t } = useTranslation();
  const { data, isLoading } = useQuery({
    queryKey: ['audit-recent'],
    queryFn: async () => {
      return apiClient.get<{ logs: AuditPreview[]; total: number }>('/audit/logs?limit=6');
    },
    refetchInterval: 30000,
  });
  const logs = data?.logs ?? [];
  return (
    <div style={{ background: '#ffffff', border: '1px solid var(--color-border-light)', borderRadius: 12, padding: '16px 18px' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 }}>
        <h3 style={{ margin: 0, fontSize: 15, fontWeight: 600, color: 'var(--color-text-primary)' }}>{t('home.recentAudit')}</h3>
        <Link to="/admin/audit" style={{ fontSize: 12, color: 'var(--color-primary-500)' }}>{t('home.viewAll')} →</Link>
      </div>
      {isLoading && <Empty text={t('home.loading')} />}
      {!isLoading && logs.length === 0 && <Empty text={t('home.noAudit')} />}
      {logs.map((l) => (
        <div key={l.id} style={{ ...itemLink, gridTemplateColumns: '1fr auto' }}>
          <span style={{ fontWeight: 500, fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            {l.username || '?'} · {l.resource}
          </span>
          <span style={{ color: 'var(--color-text-muted)', fontSize: 11 }}>{formatTime(l.created_at)}</span>
        </div>
      ))}
    </div>
  );
}
