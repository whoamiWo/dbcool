package com.nocobase.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nocobase.approval.ApprovalCcEntity;
import com.nocobase.approval.ApprovalCcRepository;
import com.nocobase.approval.ApprovalRequestEntity;
import com.nocobase.approval.ApprovalRequestRepository;
import com.nocobase.notification.NotifyDispatcher;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * E3 接入点：审批待办 / 审批结果通知（WorkflowTaskService 侧）。
 *
 * <p>通知是"审批状态流转"的下游副作用，这里直接验证两个私有 hook 的分支，
 * 避开完整引擎执行，保证通知失败/成功路径都被覆盖。
 */
class WorkflowTaskServiceNotificationTest {

    private WorkflowTaskRepository taskRepository;
    private ApprovalRequestRepository approvalRequestRepository;
    private ApprovalCcRepository approvalCcRepository;
    private NotifyDispatcher notifyDispatcher;
    private WorkflowTaskService service;
    private WorkflowInstanceRepository instanceRepository;
    private WorkflowRepository workflowRepository;

    private static final String TENANT = "t1";
    private final UUID instanceId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final UUID applicant = UUID.randomUUID();
    private final UUID assignee = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        taskRepository = mock(WorkflowTaskRepository.class);
        approvalRequestRepository = mock(ApprovalRequestRepository.class);
        approvalCcRepository = mock(ApprovalCcRepository.class);
        notifyDispatcher = mock(NotifyDispatcher.class);
        instanceRepository = mock(WorkflowInstanceRepository.class);
        workflowRepository = mock(WorkflowRepository.class);
        service = new WorkflowTaskService(
                taskRepository,
                instanceRepository,
                workflowRepository,
                mock(WorkflowEngine.class),
                mock(com.nocobase.audit.AuditService.class),
                new com.fasterxml.jackson.databind.ObjectMapper(),
                approvalRequestRepository,
                approvalCcRepository,
                notifyDispatcher);
    }

    private WorkflowInstanceEntity instance(WorkflowInstanceEntity.Status status) {
        WorkflowInstanceEntity i = new WorkflowInstanceEntity();
        i.setId(instanceId);
        i.setTenantId(TENANT);
        i.setStatus(status);
        return i;
    }

    @Test
    @DisplayName("待办通知：每个 PENDING 任务通知其处理人，deeplink 指向审批详情")
    void notifyTodoTasks_notifiesEachAssignee() {
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setId(UUID.randomUUID());
        task.setInstanceId(instanceId);
        task.setAssignee(assignee);
        when(taskRepository.findByInstanceIdAndStatus(instanceId, WorkflowTaskEntity.Status.PENDING))
                .thenReturn(List.of(task));

        ApprovalRequestEntity req = new ApprovalRequestEntity();
        req.setId(requestId);
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.of(req));

        ReflectionTestUtils.invokeMethod(service, "notifyTodoTasks", instance(
                WorkflowInstanceEntity.Status.PENDING));

        verify(notifyDispatcher).notifyOne(eq(NotifyDispatcher.APPROVAL_TODO), eq(assignee),
                org.mockito.ArgumentMatchers.argThat(p ->
                        ("/approvals/" + requestId).equals(p.deeplink())
                                && TENANT.equals(p.tenantId())));
    }

    @Test
    @DisplayName("待办通知：无 PENDING 任务 → 不发送")
    void notifyTodoTasks_noPending_noop() {
        when(taskRepository.findByInstanceIdAndStatus(any(), any())).thenReturn(List.of());

        ReflectionTestUtils.invokeMethod(service, "notifyTodoTasks", instance(
                WorkflowInstanceEntity.Status.PENDING));

        verify(notifyDispatcher, never()).notifyOne(any(), any(), any());
    }

    @Test
    @DisplayName("结果通知：申请人 + 抄送人各一条")
    void notifyResult_notifiesApplicantAndCc() {
        ApprovalRequestEntity req = new ApprovalRequestEntity();
        req.setId(requestId);
        req.setApplicantId(applicant);
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.of(req));
        UUID ccUser = UUID.randomUUID();
        when(approvalCcRepository.findByRequestId(requestId))
                .thenReturn(List.of(new ApprovalCcEntity(requestId, ccUser)));

        ReflectionTestUtils.invokeMethod(service, "notifyResult",
                instance(WorkflowInstanceEntity.Status.COMPLETED), true);

        verify(notifyDispatcher).notifyOne(eq(NotifyDispatcher.APPROVAL_RESULT), eq(applicant), any());
        verify(notifyDispatcher).notifyOne(eq(NotifyDispatcher.APPROVAL_RESULT), eq(ccUser), any());
    }

    @Test
    @DisplayName("结果通知：找不到审批单据（普通工作流）→ 不发")
    void notifyResult_noApprovalRequest_noop() {
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.empty());

        ReflectionTestUtils.invokeMethod(service, "notifyResult",
                instance(WorkflowInstanceEntity.Status.COMPLETED), true);

        verify(notifyDispatcher, never()).notifyOne(any(), any(), any());
    }

    @Test
    @DisplayName("afterAdvance：NEEDS_APPROVAL → 待办；FAILED → 结果；COMPLETED → 结果")
    void afterAdvance_dispatchByResult() {
        WorkflowInstanceEntity pending = instance(WorkflowInstanceEntity.Status.PENDING);
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setId(UUID.randomUUID());
        task.setAssignee(assignee);
        when(taskRepository.findByInstanceIdAndStatus(instanceId, WorkflowTaskEntity.Status.PENDING))
                .thenReturn(List.of(task));
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.empty());

        ReflectionTestUtils.invokeMethod(service, "afterAdvance", pending,
                WorkflowEngine.NodeResult.NEEDS_APPROVAL);
        verify(notifyDispatcher).notifyOne(eq(NotifyDispatcher.APPROVAL_TODO), eq(assignee), any());

        WorkflowInstanceEntity completed = instance(WorkflowInstanceEntity.Status.COMPLETED);
        ApprovalRequestEntity req = new ApprovalRequestEntity();
        req.setId(requestId);
        req.setApplicantId(applicant);
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.of(req));
        ReflectionTestUtils.invokeMethod(service, "afterAdvance", completed,
                WorkflowEngine.NodeResult.CONTINUE);
        verify(notifyDispatcher).notifyOne(eq(NotifyDispatcher.APPROVAL_RESULT), eq(applicant), any());
    }

    @Test
    @DisplayName("afterAdvance：审批工作流进入终态时立即同步审批单（不依赖 /approvals/mine 读时同步）")
    void afterAdvance_terminalStatus_syncsApprovalRequestImmediately() {
        com.nocobase.approval.ApprovalService approvalService =
                mock(com.nocobase.approval.ApprovalService.class);
        ReflectionTestUtils.setField(service, "approvalService", approvalService);

        WorkflowInstanceEntity completed = instance(WorkflowInstanceEntity.Status.COMPLETED);
        ApprovalRequestEntity req = new ApprovalRequestEntity();
        req.setId(requestId);
        req.setApplicantId(applicant);
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.of(req));
        when(approvalRequestRepository.findById(requestId)).thenReturn(Optional.of(req));

        ReflectionTestUtils.invokeMethod(service, "afterAdvance", completed,
                WorkflowEngine.NodeResult.CONTINUE);

        verify(approvalService).syncStatus(eq(req), isNull());
    }

    @Test
    void graphResumeCompletesWithInvalidOrEmptyNodes() {
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setId(UUID.randomUUID());
        task.setInstanceId(instanceId);
        task.setAssignee(assignee);
        task.setTenantId(TENANT);
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        task.setNodeId("n1");
        WorkflowInstanceEntity ins = instance(WorkflowInstanceEntity.Status.PENDING);
        WorkflowEntity wf = new WorkflowEntity();
        wf.setId(ins.getWorkflowId());
        wf.setEdgesJson("[{\"source\":\"n1\",\"target\":\"n2\"}]");
        wf.setNodesJson("not-json");
        when(taskRepository.findById(task.getId())).thenReturn(Optional.of(task));
        when(instanceRepository.findById(instanceId)).thenReturn(Optional.of(ins));
        when(workflowRepository.findById(ins.getWorkflowId())).thenReturn(Optional.of(wf));
        service.approveTask(TENANT, task.getId(), null, task.getAssignee());
        wf.setNodesJson("[]");
        task.setId(UUID.randomUUID());
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        when(taskRepository.findById(task.getId())).thenReturn(Optional.of(task));
        service.approveTask(TENANT, task.getId(), null, task.getAssignee());
        assertThat(ins.getStatus()).isEqualTo(WorkflowInstanceEntity.Status.COMPLETED);
    }

    @Test
    @DisplayName("通知异常不能打断主流程（异常被吞）")
    void notifyResult_exceptionSwallowed() {
        when(approvalRequestRepository.findByInstanceId(instanceId))
                .thenThrow(new RuntimeException("db down"));

        ReflectionTestUtils.invokeMethod(service, "notifyResult",
                instance(WorkflowInstanceEntity.Status.COMPLETED), true);

        // 没有抛出即通过；同时不应调用通知
        verify(notifyDispatcher, never()).notifyOne(any(), any(), any());
        assertThat(true).isTrue();
    }

    @Test
    @DisplayName("A0-3 afterAdvance FAILED → 实例创建者收到 1 条 WORKFLOW_FAILED")
    void afterAdvance_failed_notifiesOwner() {
        WorkflowFailureNotifier notifier = mock(WorkflowFailureNotifier.class);
        ReflectionTestUtils.setField(service, "failureNotifier", notifier);
        WorkflowInstanceEntity failed = instance(WorkflowInstanceEntity.Status.FAILED);
        failed.setWorkflowId(UUID.randomUUID());

        ReflectionTestUtils.invokeMethod(service, "afterAdvance",
                failed, WorkflowEngine.NodeResult.FAILED);

        verify(notifier).notifyIfFailed(eq(failed), eq(failed.getWorkflowId()),
                any(), any(), eq(TENANT));
    }

    @Test
    @DisplayName("approveTask 空 tenantId 回退 TenantContext，存在会签兄弟任务时保持等待")
    void approveTask_tenantFallbackAndCountersignWait() {
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setId(UUID.randomUUID());
        task.setInstanceId(instanceId);
        task.setAssignee(assignee);
        task.setTenantId(TENANT);
        task.setNodeId("n1");
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        WorkflowInstanceEntity ins = instance(WorkflowInstanceEntity.Status.PENDING);
        when(taskRepository.findById(task.getId())).thenReturn(Optional.of(task));
        when(taskRepository.findByInstanceIdAndNodeIdAndStatus(
                instanceId, "n1", WorkflowTaskEntity.Status.PENDING))
                .thenReturn(List.of(new WorkflowTaskEntity()));
        when(instanceRepository.findById(instanceId)).thenReturn(Optional.of(ins));

        com.nocobase.tenant.TenantContext.set(TENANT);
        try {
            var outcome = service.approveTask(null, task.getId(), "同意", assignee);
            assertThat(outcome.waitingForOthers()).isTrue();
            assertThat(outcome.pendingCount()).isEqualTo(1);
        } finally {
            com.nocobase.tenant.TenantContext.clear();
        }
    }

    @Test
    @DisplayName("rejectTask 任务 tenant_id 为空时回查实例租户，驳回同步单据状态并带意见与长标题通知")
    void rejectTask_tenantFallbackSyncAndNotifyPayload() {
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setId(UUID.randomUUID());
        task.setInstanceId(instanceId);
        task.setAssignee(assignee);
        task.setTenantId(null);
        task.setNodeId("n1");
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        WorkflowInstanceEntity ins = instance(WorkflowInstanceEntity.Status.PENDING);
        ins.setWorkflowId(UUID.randomUUID());
        WorkflowEntity wf = new WorkflowEntity();
        wf.setId(ins.getWorkflowId());
        when(taskRepository.findById(task.getId())).thenReturn(Optional.of(task));
        when(instanceRepository.findById(instanceId)).thenReturn(Optional.of(ins));
        when(workflowRepository.findById(ins.getWorkflowId())).thenReturn(Optional.of(wf));

        ApprovalRequestEntity req = new ApprovalRequestEntity();
        req.setId(requestId);
        req.setInstanceId(instanceId);
        req.setTenantId(TENANT);
        req.setApplicantId(applicant);
        req.setFormDataJson("{\"title\":\"这是一个非常非常长的请假审批标题超过二十个字符\"}");
        when(approvalRequestRepository.findByInstanceId(instanceId)).thenReturn(Optional.of(req));
        when(approvalRequestRepository.findById(requestId)).thenReturn(Optional.of(req));
        when(approvalCcRepository.findByRequestId(requestId)).thenReturn(List.of());

        com.nocobase.approval.ApprovalService approvalService =
                mock(com.nocobase.approval.ApprovalService.class);
        ReflectionTestUtils.setField(service, "approvalService", approvalService);

        com.nocobase.tenant.TenantContext.set(TENANT);
        WorkflowInstanceEntity result;
        try {
            result = service.rejectTask(" ", task.getId(), "材料不全", assignee);
        } finally {
            com.nocobase.tenant.TenantContext.clear();
        }
        // 任务 tenant_id 回查实例租户后若仍与请求租户不一致必须 404
        task.setTenantId(TENANT);
        var wrongTenant = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.rejectTask("tenant_other", task.getId(), "no", assignee));
        assertThat(wrongTenant.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
        assertThat(result.getStatus()).isEqualTo(WorkflowInstanceEntity.Status.FAILED);
        verify(approvalService).syncStatus(req, null);
        verify(notifyDispatcher).notifyOne(eq(NotifyDispatcher.APPROVAL_RESULT), eq(applicant),
                org.mockito.ArgumentMatchers.argThat(p ->
                        p.title().startsWith("审批被驳回：")
                                && p.title().endsWith("…")
                                && "审批意见：材料不全".equals(p.body())));
    }

    @Test
    @DisplayName("边界容错：空租户拒绝、同步异常与坏表单 JSON 不影响驳回结果、待办通知空 assignee 跳过")
    void defensiveBranchesAndExceptionIsolation() {
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "loadTenantTask", UUID.randomUUID(), "  "))
                .getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);

        // syncApprovalRequestQuietly 在仓储抛错时只记日志不抛出
        com.nocobase.approval.ApprovalService approvalService =
                mock(com.nocobase.approval.ApprovalService.class);
        ReflectionTestUtils.setField(service, "approvalService", approvalService);
        when(approvalRequestRepository.findById(any())).thenThrow(new RuntimeException("db error"));
        ReflectionTestUtils.invokeMethod(service, "syncApprovalRequestQuietly", UUID.randomUUID());
        verify(approvalService, never()).syncStatus(any(), any());

        // shortTitle 回退 applicant、空串兜底与坏 JSON 兜底
        String byApplicant = ReflectionTestUtils.invokeMethod(service, "shortTitle", "{\"applicant\":\"张三\"}");
        assertThat(byApplicant).isEqualTo("张三");
        assertThat((String) ReflectionTestUtils.invokeMethod(service, "shortTitle", "{bad")).isEqualTo("审批单");
        assertThat((String) ReflectionTestUtils.invokeMethod(service, "shortTitle", (String) null))
                .isEqualTo("审批单");

        // notifyTodoTasks 跳过 null assignee，仓储异常被捕获
        WorkflowTaskEntity nullAssignee = new WorkflowTaskEntity();
        when(taskRepository.findByInstanceIdAndStatus(instanceId, WorkflowTaskEntity.Status.PENDING))
                .thenReturn(List.of(nullAssignee));
        ReflectionTestUtils.invokeMethod(service, "notifyTodoTasks", instance(WorkflowInstanceEntity.Status.PENDING));
        verify(notifyDispatcher, never()).notifyOne(eq(NotifyDispatcher.APPROVAL_TODO), any(), any());

        // resolveNextNodeId 命中合法边目标
        String next = service.resolveNextNodeId("n1",
                List.of(java.util.Map.of("source", "n1", "target", "n2")),
                List.of(java.util.Map.of("id", "n1"), java.util.Map.of("id", "n2")), 0);
        assertThat(next).isEqualTo("n2");
    }

    @Test
    @DisplayName("approveByExternalBinding 工作流不存在抛 404")
    void approveByExternalBinding_missingWorkflow_throws404() {
        ApprovalRequestEntity req = new ApprovalRequestEntity();
        req.setId(requestId);
        req.setInstanceId(instanceId);
        req.setStatus(ApprovalRequestEntity.STATUS_PENDING);
        req.setExternalPushStatus("PUSHED");
        when(approvalRequestRepository.findByIdAndTenantId(requestId, TENANT)).thenReturn(Optional.of(req));
        WorkflowInstanceEntity ins = instance(WorkflowInstanceEntity.Status.PENDING);
        ins.setWorkflowId(UUID.randomUUID());
        when(instanceRepository.findLockedByIdAndTenantId(instanceId, TENANT)).thenReturn(Optional.of(ins));
        when(workflowRepository.findByIdAndTenantId(ins.getWorkflowId(), TENANT)).thenReturn(Optional.empty());

        var ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.approveByExternalBinding(TENANT, requestId, true, "ok"));
        assertThat(ex.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
    }
}
