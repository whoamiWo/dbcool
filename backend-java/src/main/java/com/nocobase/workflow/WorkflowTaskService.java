package com.nocobase.workflow;

import com.nocobase.notification.NotifyDispatcher;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nocobase.audit.AuditService;
import com.nocobase.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工作流任务审批服务（Wave4 待办池 #10 收尾）。
 *
 * <p>把此前内联在 {@code WorkflowController#approve/reject} 的任务审批与推进逻辑
 * 逐行搬迁至此，供两个入口共用：
 * <ul>
 *   <li>平台内：工作流任务页面手动审批；</li>
 *   <li>外部：钉钉审批回调（{@code DingTalkApprovalService#handleApprovalCallback}）。</li>
 * </ul>
 *
 * <p>逻辑保持与搬迁前一致（含会签等待、数组模式下游推进、APPROVAL 下一节点创建），
 * 不做行为变更；唯一新增是 rejectTask 的审计归属显式传入（webhook 无 TenantContext）。
 */
@Service
public class WorkflowTaskService {
    private static final Logger log = LoggerFactory.getLogger(WorkflowTaskService.class);

    private final WorkflowTaskRepository taskRepository;
    private final WorkflowInstanceRepository instanceRepository;
    private final WorkflowRepository workflowRepository;
    private final WorkflowEngine engine;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    private final com.nocobase.approval.ApprovalRequestRepository approvalRequestRepository;
    private final com.nocobase.approval.ApprovalCcRepository approvalCcRepository;
    @org.springframework.context.annotation.Lazy
    @org.springframework.beans.factory.annotation.Autowired
    private com.nocobase.approval.ApprovalService approvalService;
    private final com.nocobase.notification.NotifyDispatcher notifyDispatcher;

    /** R2：统一失败通知（实例终态为准）。测试构造时可缺省。 */
    @org.springframework.beans.factory.annotation.Autowired
    private WorkflowFailureNotifier failureNotifier;

    public WorkflowTaskService(WorkflowTaskRepository taskRepository,
                               WorkflowInstanceRepository instanceRepository,
                               WorkflowRepository workflowRepository,
                               WorkflowEngine engine,
                               AuditService auditService,
                               ObjectMapper objectMapper,
                               com.nocobase.approval.ApprovalRequestRepository approvalRequestRepository,
                               com.nocobase.approval.ApprovalCcRepository approvalCcRepository,
                               com.nocobase.notification.NotifyDispatcher notifyDispatcher) {
        this.taskRepository = taskRepository;
        this.instanceRepository = instanceRepository;
        this.workflowRepository = workflowRepository;
        this.engine = engine;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.approvalRequestRepository = approvalRequestRepository;
        this.approvalCcRepository = approvalCcRepository;
        this.notifyDispatcher = notifyDispatcher;
    }

    /** 审批结果：instance=更新后的实例；waitingForOthers=会签剩余；pendingCount=剩余未审批数。 */
    public record ApproveOutcome(WorkflowInstanceEntity instance, boolean waitingForOthers, int pendingCount) {}

    /**
     * 审批通过任务并推进工作流。
     *
     * @return 更新后的工作流实例（PENDING=等待会签/下一审批节点，COMPLETED=全部完成）
     * @throws ResponseStatusException 404（任务不存在）/ 400（任务已处理）
     */
    /**
     * 带租户与操作人校验的审批通过：任务及其所属实例必须属于当前租户，
     * 且操作人必须是任务指派人或同租户管理员。
     */
    @Transactional
    public ApproveOutcome approveTask(String tenantId, UUID taskId, String comment, UUID operatorId) {
        String effectiveTenant = (tenantId != null && !tenantId.isBlank())
                ? tenantId : TenantContext.currentTenantId();
        WorkflowTaskEntity task = loadTenantTask(taskId, effectiveTenant);
        assertOperatorAllowed(task, operatorId);
        if (task.getStatus() != WorkflowTaskEntity.Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task 已处理");
        }

        task.setStatus(WorkflowTaskEntity.Status.APPROVED);
        task.setComment(comment);
        task.setFinishedAt(Instant.now());
        taskRepository.save(task);

        // Week 41 复核 D4b.5 会签:同一审批节点若还有其他人未审批,则不推进工作流。
        // 单人审批时该列表为空,行为与改造前完全一致(向后兼容)。
        if (task.getNodeId() != null) {
            List<WorkflowTaskEntity> pendingSiblings = taskRepository.findByInstanceIdAndNodeIdAndStatus(
                    task.getInstanceId(), task.getNodeId(), WorkflowTaskEntity.Status.PENDING);
            if (!pendingSiblings.isEmpty()) {
                WorkflowInstanceEntity waiting =
                        instanceRepository.findById(task.getInstanceId()).orElseThrow();
                return new ApproveOutcome(waiting, true, pendingSiblings.size());
            }
        }

        // 推进实例到下一个节点 — 重新触发 trigger 逻辑(简化)
        WorkflowInstanceEntity instance = instanceRepository.findById(task.getInstanceId()).orElseThrow();
        WorkflowEntity w = workflowRepository.findById(instance.getWorkflowId()).orElseThrow();

        // 标记实例 RUNNING
        instance.setStatus(WorkflowInstanceEntity.Status.RUNNING);
        instanceRepository.save(instance);

        // Wave4 待办池 #10 收尾：图模式（edges 非空）→ 用引擎图遍历续跑下游节点，
        // 支持 CONDITION 分支 / HTTP / DINGTALK_APPROVAL 等引擎能力（此前仅数组模式
        // 有推进逻辑，图模式工作流审批通过后实例停留在当前节点不再前进）。
        List<Map<String, Object>> graphEdges;
        try {
            graphEdges = objectMapper.readValue(w.getEdgesJson(),
                    new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            graphEdges = List.of();
        }
        if (!graphEdges.isEmpty()) {
            List<Map<String, Object>> graphNodes;
            try {
                graphNodes = objectMapper.readValue(w.getNodesJson(),
                        new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception e) {
                graphNodes = List.of();
            }
            UUID approvalRequestId = approvalRequestRepository.findByInstanceId(instance.getId())
                    .map(com.nocobase.approval.ApprovalRequestEntity::getId).orElse(null);
            String nextNodeId = resolveNextNodeId(task.getNodeId(), graphEdges, graphNodes,
                    instance.getCurrentNodeIndex());
            if (nextNodeId == null) {
                // 当前已是最后一个节点 → 完成
                instance.setStatus(WorkflowInstanceEntity.Status.COMPLETED);
                instance.setFinishedAt(Instant.now());
                instanceRepository.save(instance);
                notifyResult(instance, true);
                syncApprovalRequestQuietly(approvalRequestId);
                return new ApproveOutcome(instance, false, 0);
            }
            WorkflowEngine.NodeResult result =
                    engine.executeGraphFrom(instance, graphNodes, graphEdges, nextNodeId, w.getCreatedBy(), approvalRequestId);
            log.info("[workflow-task] 图模式推进完成 instance={} result={}", instance.getId(), result);
            afterAdvance(instance, result);
            return new ApproveOutcome(instance, false, 0);
        }

        // 继续执行后续节点
        List<Map<String, Object>> nodes;
        try {
            nodes = objectMapper.readValue(w.getNodesJson(),
                    new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            nodes = List.of();
        }

        int nextIdx = instance.getCurrentNodeIndex() + 1;
        UUID approvalRequestId = approvalRequestRepository.findByInstanceId(instance.getId())
                .map(com.nocobase.approval.ApprovalRequestEntity::getId).orElse(null);
        WorkflowEngine.NodeResult result = engine.executeFrom(
                instance, nodes, nextIdx, w.getCreatedBy(), approvalRequestId);
        afterAdvance(instance, result);
        return new ApproveOutcome(instance, false, 0);
    }

    /**
     * 驳回任务并把实例置为 FAILED。
     * 仅允许同租户的指定审批人或同租户管理员（HTTP 入口强制要求已认证用户）。
     */
    @Transactional
    public WorkflowInstanceEntity rejectTask(String tenantId, UUID taskId, String comment, UUID auditActor) {
        String effectiveTenant = (tenantId != null && !tenantId.isBlank())
                ? tenantId : TenantContext.currentTenantId();
        WorkflowTaskEntity task = loadTenantTask(taskId, effectiveTenant);
        assertOperatorAllowed(task, auditActor);
        if (task.getStatus() != WorkflowTaskEntity.Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task 已处理");
        }
        task.setStatus(WorkflowTaskEntity.Status.REJECTED);
        task.setComment(comment);
        task.setFinishedAt(Instant.now());
        taskRepository.save(task);

        WorkflowInstanceEntity instance = instanceRepository.findById(task.getInstanceId()).orElseThrow();
        instance.setStatus(WorkflowInstanceEntity.Status.FAILED);
        instance.setErrorMessage("用户在节点 " + task.getNodeId() + " 拒绝");
        instance.setFinishedAt(Instant.now());
        instanceRepository.save(instance);

        WorkflowEntity wf = workflowRepository.findById(instance.getWorkflowId()).orElse(null);
        String auditTenant = (TenantContext.currentTenantId() != null)
                ? TenantContext.currentTenantId() : instance.getTenantId();
        UUID actor = (auditActor != null) ? auditActor : task.getAssignee();
        auditService.log(auditTenant, actor, null,
                "REJECT", "workflow_task", task.getId().toString(),
                Map.of("workflow", wf != null ? wf.getId().toString() : "", "comment", task.getComment() == null ? "" : task.getComment()));

        // 审批被驳回：立即同步审批单状态并通知申请人/抄送人（不再误发“工作流执行失败”）
        UUID approvalRequestId = approvalRequestRepository.findByInstanceId(instance.getId())
                .map(com.nocobase.approval.ApprovalRequestEntity::getId).orElse(null);
        syncApprovalRequestQuietly(approvalRequestId);
        notifyResult(instance, false, task.getComment());
        return instance;
    }

    /** 由 V83 精确绑定得到的单一 request 推进，拒绝冲突结果与普通本地节点。 */
    @Transactional
    public boolean approveByExternalBinding(String tenantId, UUID requestId,
                                             boolean agree, String comment) {
        var request = approvalRequestRepository.findByIdAndTenantId(requestId, tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "审批绑定不存在"));
        if (!"PUSHED".equals(request.getExternalPushStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "OA 实例尚未完成外推绑定");
        }
        if (!ApprovalRequestEntityStatus.PENDING.equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "审批单据已终结，拒绝重放");
        }
        WorkflowInstanceEntity instance = instanceRepository.findLockedByIdAndTenantId(
                request.getInstanceId(), tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工作流绑定不存在"));
        if (instance.getStatus() != WorkflowInstanceEntity.Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工作流实例不处于外部等待状态");
        }
        WorkflowEntity workflow = workflowRepository.findByIdAndTenantId(
                instance.getWorkflowId(), tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工作流不存在"));
        List<Map<String, Object>> nodes = nodes(workflow.getNodesJson());
        if (instance.getCurrentNodeIndex() < 0 || instance.getCurrentNodeIndex() >= nodes.size()
                || !"DINGTALK_APPROVAL".equals(nodes.get(instance.getCurrentNodeIndex()).get("type"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前节点不是外部审批节点");
        }
        if (!agree) {
            instance.setStatus(WorkflowInstanceEntity.Status.FAILED);
            instance.setErrorMessage("钉钉 OA 审批驳回");
            instance.setFinishedAt(Instant.now());
            instanceRepository.save(instance);
            syncExternalRequest(request, instance);
            notifyResult(instance, false);
            return true;
        }

        List<Map<String, Object>> edges = edges(workflow.getEdgesJson());
        int nextIndex = instance.getCurrentNodeIndex() + 1;
        if (nextIndex >= nodes.size()) {
            instance.setStatus(WorkflowInstanceEntity.Status.COMPLETED);
            instance.setFinishedAt(Instant.now());
            instanceRepository.save(instance);
            syncExternalRequest(request, instance);
            notifyResult(instance, true);
            return true;
        }
        instance.setStatus(WorkflowInstanceEntity.Status.RUNNING);
        instanceRepository.save(instance);
        WorkflowEngine.NodeResult result;
        if (!edges.isEmpty()) {
            result = engine.executeGraphFrom(instance, nodes, edges,
                    String.valueOf(nodes.get(nextIndex).get("id")), workflow.getCreatedBy(), requestId);
        } else {
            result = engine.executeFrom(instance, nodes, nextIndex, workflow.getCreatedBy(), requestId);
        }
        afterAdvance(instance, result);
        syncExternalRequest(request, instance);
        return true;
    }

    private void syncExternalRequest(com.nocobase.approval.ApprovalRequestEntity request,
                                     WorkflowInstanceEntity instance) {
        String status = switch (instance.getStatus()) {
            case COMPLETED -> "APPROVED";
            case FAILED -> "REJECTED";
            case TERMINATED -> "CANCELED";
            default -> "PENDING";
        };
        request.setStatus(status);
        if (!"PENDING".equals(status)) {
            request.setFinishedAt(instance.getFinishedAt() == null ? Instant.now() : instance.getFinishedAt());
        }
        approvalRequestRepository.save(request);
        approvalService.syncStatus(request, instance);
    }

    private List<Map<String, Object>> nodes(String json) {
        try { return objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {}); }
        catch (Exception e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "工作流节点无效"); }
    }

    private List<Map<String, Object>> edges(String json) {
        try { return objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {}); }
        catch (Exception e) { return List.of(); }
    }

    /** 防止本地类型字符串拼写漂移。 */
    private static final class ApprovalRequestEntityStatus {
        private static final String PENDING = com.nocobase.approval.ApprovalRequestEntity.STATUS_PENDING;
    }

    // ============================================================
    //  E3 通知（审批待办 / 审批结果）
    // ============================================================

    private void afterAdvance(WorkflowInstanceEntity instance, WorkflowEngine.NodeResult result) {
        if (result == WorkflowEngine.NodeResult.NEEDS_APPROVAL) {
            notifyTodoTasks(instance);
        } else if (result == WorkflowEngine.NodeResult.CONTINUE
                && instance.getStatus() == WorkflowInstanceEntity.Status.COMPLETED) {
            notifyResult(instance, true);
        } else if (result == WorkflowEngine.NodeResult.FAILED) {
            notifyResult(instance, false);
            if (failureNotifier != null) {
                failureNotifier.notifyIfFailed(instance, instance.getWorkflowId(),
                        null, null, instance.getTenantId());
            }
        }
        // 审批工作流进入终态时立即投影审批单并回写业务记录；
        // 不能依赖后续 /approvals/mine 等查询读时同步，否则订单状态会延迟回写甚至覆盖后续更新。
        if (instance.getStatus() == WorkflowInstanceEntity.Status.COMPLETED
                || instance.getStatus() == WorkflowInstanceEntity.Status.FAILED
                || instance.getStatus() == WorkflowInstanceEntity.Status.TERMINATED) {
            try {
                approvalRequestRepository.findByInstanceId(instance.getId())
                        .map(com.nocobase.approval.ApprovalRequestEntity::getId)
                        .ifPresent(this::syncApprovalRequestQuietly);
            } catch (Exception e) {
                log.warn("[workflow-task] 审批单据同步失败 instance={}: {}", instance.getId(), e.getMessage());
            }
        }
    }

    /** 给当前所有 PENDING 任务的处理人发「待审批」。 */
    private void notifyTodoTasks(WorkflowInstanceEntity instance) {
        try {
            List<WorkflowTaskEntity> pending = taskRepository.findByInstanceIdAndStatus(
                    instance.getId(), WorkflowTaskEntity.Status.PENDING);
            if (pending.isEmpty()) return;
            String deeplink = approvalRequestRepository.findByInstanceId(instance.getId())
                    .map(r -> "/approvals/" + r.getId())
                    .orElse("/tasks");
            for (WorkflowTaskEntity task : pending) {
                if (task.getAssignee() == null) continue;
                notifyDispatcher.notifyOne(NotifyDispatcher.APPROVAL_TODO, task.getAssignee(),
                        new NotifyDispatcher.Payload(instance.getTenantId(),
                                "待你审批", "有一条新的审批待办",
                                instance.getId().toString(), deeplink, "HIGH",
                                "approval-todo:" + task.getId()));
            }
        } catch (Exception e) {
            log.warn("[workflow-task] 待办通知失败 instance={}: {}", instance.getId(), e.getMessage());
        }
    }

    /** 审批结束时通知申请人 + 抄送人（APPROVAL_RESULT）。 */
    private void notifyResult(WorkflowInstanceEntity instance, boolean approved) {
        notifyResult(instance, approved, null);
    }

    private void notifyResult(WorkflowInstanceEntity instance, boolean approved, String comment) {
        try {
            var req = approvalRequestRepository.findByInstanceId(instance.getId()).orElse(null);
            if (req == null) return;
            String title = (approved ? "审批已通过：" : "审批被驳回：") + shortTitle(req.getFormDataJson());
            String body = comment != null && !comment.isBlank()
                    ? "审批意见：" + comment
                    : (approved ? "你的申请已审批通过，点击查看详情" : "你的申请已被驳回，点击查看详情与原因");
            String deeplink = "/approvals/" + req.getId();
            notifyDispatcher.notifyOne(NotifyDispatcher.APPROVAL_RESULT, req.getApplicantId(),
                    new NotifyDispatcher.Payload(instance.getTenantId(), title, body,
                            req.getId().toString(), deeplink, approved ? "NORMAL" : "HIGH",
                            "approval-result:" + req.getId()));
            for (var cc : approvalCcRepository.findByRequestId(req.getId())) {
                notifyDispatcher.notifyOne(NotifyDispatcher.APPROVAL_RESULT, cc.getUserId(),
                        new NotifyDispatcher.Payload(instance.getTenantId(), title,
                                title + "（你关注的一条审批已结束）", req.getId().toString(), deeplink,
                                "NORMAL", "approval-cc:" + req.getId()));
            }
        } catch (Exception e) {
            log.warn("[workflow-task] 审批结果通知失败 instance={}: {}", instance.getId(), e.getMessage());
        }
    }

    /** 按当前节点出边解析下一审批/处理节点 ID；无出边时退回数组下标+1。 */
    String resolveNextNodeId(String currentNodeId, List<Map<String, Object>> edges,
                             List<Map<String, Object>> nodes, int currentNodeIndex) {
        if (currentNodeId != null) {
            for (Map<String, Object> e : edges) {
                if (currentNodeId.equals(String.valueOf(e.get("source")))) {
                    String target = String.valueOf(e.get("target"));
                    for (Map<String, Object> n : nodes) {
                        if (target.equals(String.valueOf(n.get("id")))) return target;
                    }
                }
            }
        }
        int nextIdx = currentNodeIndex + 1;
        return nextIdx < nodes.size() ? String.valueOf(nodes.get(nextIdx).get("id")) : null;
    }

    private WorkflowTaskEntity loadTenantTask(UUID taskId, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少租户上下文");
        }
        WorkflowTaskEntity task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task 不存在"));
        // task.tenant_id 为冗余字段：为空时回查 instance.tenant_id，两者均须与当前租户一致。
        String taskTenant = task.getTenantId();
        if (taskTenant == null || taskTenant.isBlank()) {
            taskTenant = instanceRepository.findById(task.getInstanceId())
                    .map(WorkflowInstanceEntity::getTenantId).orElse(null);
        }
        if (!tenantId.equals(taskTenant)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Task 不存在");
        }
        return task;
    }

    private void assertOperatorAllowed(WorkflowTaskEntity task, UUID operatorId) {
        // HTTP 审批入口必须显式携带已认证操作人；外部回调走 approveByExternalBinding 精确绑定入口。
        if (operatorId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少已认证的操作人");
        }
        if (task.getAssignee() != null && task.getAssignee().equals(operatorId)) return;
        // 管理员角色仅可在本租户（loadTenantTask 已强制校验 task 与 tenantId 一致）内代办处理。
        var ctx = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (ctx != null && ctx.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "您不是该审批任务的审批人，无权操作");
    }

    private void syncApprovalRequestQuietly(UUID approvalRequestId) {
        if (approvalRequestId == null || approvalService == null) return;
        try {
            approvalRequestRepository.findById(approvalRequestId)
                    .ifPresent(r -> approvalService.syncStatus(r, null));
        } catch (Exception e) {
            log.warn("[workflow-task] 同步审批单据状态失败 requestId={}: {}", approvalRequestId, e.getMessage());
        }
    }

    private String shortTitle(String formDataJson) {
        try {
            var m = new com.fasterxml.jackson.databind.ObjectMapper().readTree(formDataJson == null ? "{}" : formDataJson);
            String t = m.path("title").asText("");
            if (t.isEmpty()) t = m.path("applicant").asText("");
            return t.isEmpty() ? "审批单" : (t.length() > 20 ? t.substring(0, 20) + "…" : t);
        } catch (Exception e) {
            return "审批单";
        }
    }
}
