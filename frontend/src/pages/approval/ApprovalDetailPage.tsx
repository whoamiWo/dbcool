import { useCallback, useEffect, useState } from 'react';
import { useNavigate, useParams, Link } from 'react-router-dom';
import {
  ArrowLeft, CheckCircle2, XCircle, RotateCcw, Clock,
  MessageSquare, Table2, Download, User as UserIcon,
} from 'lucide-react';
import apiClient from '@/api/client';
import type { TemplateField } from './ApprovalCenterPage';

interface TrailStep {
  taskId: string;
  nodeId: string;
  nodeName?: string;
  assignee: string | null;
  assigneeName?: string;
  status: string;
  comment: string | null;
  createdAt: string | null;
  finishedAt: string | null;
}

interface ApprovalDetailData {
  id: string;
  templateName?: string;
  status: string;
  submittedAt: string;
  finishedAt?: string | null;
  applicantName?: string;
  formData?: Record<string, unknown>;
  fields?: TemplateField[];
  trail?: TrailStep[];
  cc?: string[];
  myTaskId?: string | null;
  canApprove?: boolean;
  canCancel?: boolean;
  bizCollection?: string | null;
  bizRecordId?: string | null;
}

const STATUS_LABEL: Record<string, string> = {
  PENDING: '审批中', APPROVED: '已通过', REJECTED: '已驳回', CANCELED: '已撤回',
  APPROVED_TASK: '已同意', REJECTED_TASK: '已拒绝',
};

const STATUS_TONE: Record<string, { bg: string; fg: string }> = {
  PENDING: { bg: '#fffbeb', fg: '#d97706' },
  APPROVED: { bg: '#ecfdf5', fg: '#059669' },
  REJECTED: { bg: '#fef2f2', fg: '#dc2626' },
  CANCELED: { bg: '#f1f5f9', fg: '#64748b' },
};

/** 内置字段名 → 中文友好标签映射 */
const FIELD_LABELS: Record<string, string> = {
  title: '审批标题', reason: '申请事由', applicant: '申请人', leave_type: '请假类型',
  start_date: '开始日期', end_date: '结束日期', days: '请假天数', amount: '金额(元)',
  category: '费用类别', expense_date: '发生日期', company: '客户名称', phone: '联系电话',
};

export function ApprovalDetailPage() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const [data, setData] = useState<ApprovalDetailData | null>(null);
  const [loading, setLoading] = useState(true);
  const [acting, setActing] = useState(false);
  const [comment, setComment] = useState('');
  const [message, setMessage] = useState<{ type: 'ok' | 'err'; text: string } | null>(null);
  const [rejectMode, setRejectMode] = useState(false);

  const load = useCallback(() => {
    if (!id) return;
    setLoading(true);
    apiClient.get<{ data: ApprovalDetailData }>(`/approvals/${id}`)
      .then(r => setData((r?.data ?? r) as ApprovalDetailData))
      .catch(e => setMessage({ type: 'err', text: e?.response?.data?.message ?? e?.message ?? '加载失败' }))
      .finally(() => setLoading(false));
  }, [id]);

  useEffect(load, [load]);

  const act = async (action: 'approve' | 'reject' | 'cancel') => {
    if (!data) return;
    if (action === 'reject' && !comment.trim()) {
      setRejectMode(true);
      setMessage({ type: 'err', text: '驳回申请时请填写驳回原因，以便申请人修改' });
      return;
    }
    setActing(true);
    setMessage(null);
    try {
      if (action === 'cancel') {
        await apiClient.post(`/approvals/${data.id}/cancel`, {});
        setMessage({ type: 'ok', text: '已撤回申请，关联业务台账状态已同步更新。' });
      } else {
        const taskId = data.myTaskId;
        if (!taskId) {
          setMessage({ type: 'err', text: '当前审批任务不在你的待办中（可能已被处理）' });
          setActing(false);
          return;
        }
        await apiClient.post(`/workflows/tasks/${taskId}/${action}`, { comment: comment || (action === 'approve' ? '同意' : '') });
        setMessage({ type: 'ok', text: action === 'approve' ? '已通过审批！系统已同步更新业务台账并通知申请人。' : '已驳回该申请并通知申请人。' });
      }
      setRejectMode(false);
      setComment('');
      load();
    } catch (e) {
      const err = e as { response?: { data?: { message?: string } }; message?: string };
      setMessage({ type: 'err', text: err?.response?.data?.message ?? err?.message ?? '操作失败' });
    } finally {
      setActing(false);
    }
  };

  const exportLedger = async () => {
    if (!data?.bizCollection) return;
    try {
      const res = await apiClient.get(`/approvals/ledger/${data.bizCollection}/export`, { responseType: 'blob' });
      const url = URL.createObjectURL(new Blob([res as unknown as BlobPart], { type: 'text/csv;charset=utf-8' }));
      const a = document.createElement('a');
      a.href = url;
      a.download = `${data.bizCollection}_台账.csv`;
      a.click();
      URL.revokeObjectURL(url);
    } catch {
      setMessage({ type: 'err', text: '台账导出失败' });
    }
  };

  if (loading) return <div style={{ padding: 40, textAlign: 'center', color: '#64748b' }}>正在加载审批详情…</div>;
  if (!data) return <div style={{ padding: 40, textAlign: 'center', color: '#dc2626' }}>{message?.text || '审批单不存在或无权查看'}</div>;

  const tone = STATUS_TONE[data.status] || STATUS_TONE.PENDING;
  const fieldLabelMap: Record<string, string> = { ...FIELD_LABELS };
  for (const f of data.fields || []) fieldLabelMap[f.name] = f.label || f.name;
  const entries = Object.entries(data.formData || {}).filter(([k]) => k !== 'collectionName' && k !== 'bizRecordId');

  return (
    <div style={{ maxWidth: 960, margin: '0 auto' }}>
      <button
        type="button"
        onClick={() => navigate('/approvals')}
        style={{ display: 'inline-flex', alignItems: 'center', gap: 4, background: 'none', border: 'none', color: '#64748b', fontSize: 13, cursor: 'pointer', padding: 0, marginBottom: 14 }}
      >
        <ArrowLeft size={15} /> 返回审批中心
      </button>

      <div style={{ background: '#ffffff', borderRadius: 14, border: '1px solid var(--color-border-light)', padding: '24px 28px', marginBottom: 16 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', flexWrap: 'wrap', gap: 12 }}>
          <div>
            <h1 style={{ margin: 0, fontSize: 22, fontWeight: 700, color: '#0f172a' }}>{data.templateName || '审批详情'}</h1>
            <p style={{ margin: '8px 0 0', fontSize: 13, color: '#64748b', display: 'flex', alignItems: 'center', gap: 14, flexWrap: 'wrap' }}>
              <span><UserIcon size={13} style={{ verticalAlign: -2 }} /> 申请人：{data.applicantName || '-'}</span>
              <span><Clock size={13} style={{ verticalAlign: -2 }} /> 提交时间：{new Date(data.submittedAt).toLocaleString('zh-CN')}</span>
            </p>
          </div>
          <span style={{ fontSize: 14, fontWeight: 700, padding: '6px 16px', borderRadius: 20, background: tone.bg, color: tone.fg }}>
            {STATUS_LABEL[data.status] || data.status}
          </span>
        </div>
      </div>

      {message && (
        <div role="status" style={{ padding: '11px 16px', borderRadius: 10, marginBottom: 16, fontSize: 13.5, background: message.type === 'ok' ? '#ecfdf5' : '#fef2f2', color: message.type === 'ok' ? '#059669' : '#dc2626' }}>
          {message.text}
        </div>
      )}

      <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1.4fr) minmax(0, 1fr)', gap: 16 }}>
        {/* 申请表单内容 */}
        <div style={{ background: '#ffffff', borderRadius: 14, border: '1px solid var(--color-border-light)', padding: '20px 24px' }}>
          <h2 style={{ margin: '0 0 16px', fontSize: 16, fontWeight: 600, color: '#1e293b' }}>申请内容</h2>
          <dl style={{ margin: 0, display: 'grid', gridTemplateColumns: '110px 1fr', rowGap: 13, columnGap: 12, fontSize: 13.5 }}>
            {entries.map(([k, v]) => (
              <div key={k} style={{ display: 'contents' }}>
                <dt style={{ color: '#64748b', fontWeight: 500 }}>{fieldLabelMap[k] || k}</dt>
                <dd style={{ margin: 0, color: '#1e293b', wordBreak: 'break-word', whiteSpace: 'pre-wrap' }}>{v === null || v === undefined || v === '' ? '—' : String(v)}</dd>
              </div>
            ))}
          </dl>

          {data.bizCollection && (
            <div style={{ marginTop: 20, paddingTop: 16, borderTop: '1px dashed #e2e8f0', display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
              <Link
                to={`/designer/collections/${data.bizCollection}`}
                style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '8px 14px', borderRadius: 8, background: '#eff6ff', color: '#1d4ed8', fontSize: 13, fontWeight: 500, textDecoration: 'none' }}
              >
                <Table2 size={15} /> 查看关联业务台账
              </Link>
              <button
                type="button"
                onClick={exportLedger}
                style={{ display: 'inline-flex', alignItems: 'center', gap: 5, padding: '8px 14px', borderRadius: 8, background: '#ffffff', border: '1px solid var(--color-border-medium)', color: '#334155', fontSize: 13, cursor: 'pointer' }}
              >
                <Download size={14} /> 导出台账 CSV
              </button>
            </div>
          )}
        </div>

        {/* 审批进度时间线 */}
        <div style={{ background: '#ffffff', borderRadius: 14, border: '1px solid var(--color-border-light)', padding: '20px 24px' }}>
          <h2 style={{ margin: '0 0 18px', fontSize: 16, fontWeight: 600, color: '#1e293b' }}>审批进度</h2>
          <div>
            <TimelineNode title="提交申请" subtitle={data.applicantName || '申请人'} time={data.submittedAt} state="done" first />
            {(data.trail || []).map((t) => {
              const isPending = t.status === 'PENDING';
              const isApproved = t.status === 'APPROVED';
              const isRejected = t.status === 'REJECTED';
              return (
                <TimelineNode
                  key={t.taskId}
                  title={t.nodeName && t.nodeName !== t.nodeId ? t.nodeName : (isPending ? '待审批节点' : '审批节点')}
                  subtitle={`审批人：${t.assigneeName || (t.assignee ? t.assignee.slice(0, 8) : '待定')}`}
                  time={t.finishedAt || t.createdAt}
                  state={isApproved ? 'done' : isRejected ? 'rejected' : isPending ? 'current' : 'muted'}
                  comment={t.comment}
                  statusText={isApproved ? '已同意' : isRejected ? '已驳回' : isPending ? '处理中' : t.status}
                />
              );
            })}
            {data.status !== 'PENDING' && (
              <TimelineNode
                title={STATUS_LABEL[data.status] || '流程结束'}
                subtitle={data.finishedAt ? new Date(data.finishedAt).toLocaleString('zh-CN') : ''}
                state={data.status === 'APPROVED' ? 'done' : data.status === 'REJECTED' ? 'rejected' : 'muted'}
                last
              />
            )}
          </div>
        </div>
      </div>

      {/* 审批操作区 */}
      {(data.canApprove || data.canCancel) && (
        <div style={{ marginTop: 16, background: '#ffffff', borderRadius: 14, border: '1px solid rgba(37,99,235,0.22)', padding: '20px 24px' }}>
          <h2 style={{ margin: '0 0 10px', fontSize: 16, fontWeight: 600, color: '#1e293b', display: 'flex', alignItems: 'center', gap: 6 }}>
            <MessageSquare size={17} style={{ color: '#2563eb' }} /> 审批处理
          </h2>
          <textarea
            value={comment}
            onChange={e => setComment(e.target.value)}
            placeholder={rejectMode ? '请输入驳回原因（必填）' : '填写审批意见（同意可不填，驳回必填）'}
            rows={3}
            style={{ width: '100%', boxSizing: 'border-box', padding: '10px 12px', borderRadius: 8, border: '1px solid var(--color-border-medium)', fontSize: 13.5, resize: 'vertical', outline: 'none' }}
          />
          <div style={{ display: 'flex', gap: 10, marginTop: 14, flexWrap: 'wrap' }}>
            {data.canApprove && (
              <>
                <button
                  type="button"
                  disabled={acting}
                  onClick={() => act('approve')}
                  style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '9px 22px', borderRadius: 8, border: 'none', background: '#2563eb', color: '#fff', fontSize: 14, fontWeight: 600, cursor: 'pointer', opacity: acting ? 0.7 : 1 }}
                >
                  <CheckCircle2 size={16} /> {acting ? '处理中…' : '同意'}
                </button>
                <button
                  type="button"
                  disabled={acting}
                  onClick={() => act('reject')}
                  style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '9px 20px', borderRadius: 8, border: '1px solid #fecaca', background: '#fff1f2', color: '#dc2626', fontSize: 14, fontWeight: 600, cursor: 'pointer' }}
                >
                  <XCircle size={16} /> 驳回
                </button>
              </>
            )}
            {data.canCancel && (
              <button
                type="button"
                disabled={acting}
                onClick={() => act('cancel')}
                style={{ marginLeft: 'auto', display: 'inline-flex', alignItems: 'center', gap: 5, padding: '9px 16px', borderRadius: 8, border: '1px solid var(--color-border-medium)', background: '#fff', color: '#475569', fontSize: 13, cursor: 'pointer' }}
              >
                <RotateCcw size={14} /> 撤回申请
              </button>
            )}
          </div>
        </div>
      )}
    </div>
  );
}

function TimelineNode({
  title, subtitle, time, state, comment, statusText, last,
}: {
  title: string; subtitle: string; time?: string | null;
  state: 'done' | 'current' | 'rejected' | 'muted'; comment?: string | null;
  statusText?: string; first?: boolean; last?: boolean;
}) {
  const dotColor = state === 'done' ? '#059669' : state === 'rejected' ? '#dc2626' : state === 'current' ? '#2563eb' : '#94a3b8';
  return (
    <div style={{ display: 'flex', gap: 12 }}>
      <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center' }}>
        <div style={{ width: 12, height: 12, borderRadius: '50%', background: dotColor, boxShadow: state === 'current' ? '0 0 0 4px rgba(37,99,235,0.14)' : 'none', marginTop: 4, flexShrink: 0 }} />
        {!last && <div style={{ width: 2, flex: 1, minHeight: 38, background: '#e2e8f0', margin: '4px 0' }} />}
      </div>
      <div style={{ flex: 1, paddingBottom: last ? 0 : 16 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <strong style={{ fontSize: 13.5, color: '#1e293b' }}>{title}</strong>
          {statusText && <span style={{ fontSize: 11.5, color: dotColor, fontWeight: 600 }}>{statusText}</span>}
        </div>
        <div style={{ fontSize: 12, color: '#64748b', marginTop: 3 }}>{subtitle}</div>
        {time && <div style={{ fontSize: 11, color: '#94a3b8', marginTop: 2 }}>{new Date(time).toLocaleString('zh-CN')}</div>}
        {comment && (
          <div style={{ marginTop: 6, padding: '7px 10px', borderRadius: 6, background: '#f8fafc', fontSize: 12.5, color: '#334155' }}>
            意见：{comment}
          </div>
        )}
      </div>
    </div>
  );
}
