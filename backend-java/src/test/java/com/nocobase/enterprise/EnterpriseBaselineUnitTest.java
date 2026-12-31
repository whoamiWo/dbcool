package com.nocobase.enterprise;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.nocobase.auth.PasswordPolicy;
import com.nocobase.meta.CollectionService;
import com.nocobase.meta.FieldDef;
import com.nocobase.workflow.WorkflowInstanceEntity;
import com.nocobase.workflow.WorkflowTaskEntity;
import com.nocobase.workflow.WorkflowTaskService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * 企业可用性基线新增能力单元测试：密码策略与审批任务越权拦截。
 */
class EnterpriseBaselineUnitTest {

    @Test
    void passwordPolicy_rejectsShortAndWeakAndNumericOnly() {
        assertThrows(ResponseStatusException.class, () -> PasswordPolicy.validate("a1b2", "admin"));
        assertThrows(ResponseStatusException.class, () -> PasswordPolicy.validate("admin123", "admin"));
        assertThrows(ResponseStatusException.class, () -> PasswordPolicy.validate("12345678", "admin"));
        assertThrows(ResponseStatusException.class, () -> PasswordPolicy.validate("abcdefgh", "admin"));
    }

    @Test
    void passwordPolicy_acceptsStrongPassword() {
        assertDoesNotThrow(() -> PasswordPolicy.validate("Leave@2026Ok", "zhangsan"));
        assertDoesNotThrow(() -> PasswordPolicy.validate("DbCool2026Secure", "admin"));
    }

    @Test
    void passwordPolicy_rejectsUsernameEmbedded() {
        assertThrows(ResponseStatusException.class, () -> PasswordPolicy.validate("zhangsan2026", "zhangsan"));
    }

    @Test
    void approveTask_rejectsNonAssigneeUser() {
        // 验证 WorkflowTaskService 对非指派人返回 403（仅依赖 taskRepository 与 auditService 即可走到权限判断）
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        UUID taskId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        task.setId(taskId);
        task.setAssignee(ownerId);
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        task.setTenantId("default");

        var taskRepo = mock(com.nocobase.workflow.WorkflowTaskRepository.class);
        when(taskRepo.findById(taskId)).thenReturn(java.util.Optional.of(task));
        var audit = mock(com.nocobase.audit.AuditService.class);

        WorkflowTaskService svc = new WorkflowTaskService(
                taskRepo, mock(com.nocobase.workflow.WorkflowInstanceRepository.class),
                mock(com.nocobase.workflow.WorkflowRepository.class), null,
                audit, new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.nocobase.approval.ApprovalRequestRepository.class),
                mock(com.nocobase.approval.ApprovalCcRepository.class),
                mock(com.nocobase.notification.NotifyDispatcher.class));

        UUID intruder = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(intruder.toString(), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        try {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> svc.approveTask("default", taskId, "越权测试", intruder));
            assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void approveTask_allowsAdminOverrideWithAudit() {
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        UUID taskId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        task.setId(taskId);
        task.setAssignee(ownerId);
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        task.setInstanceId(UUID.randomUUID());
        task.setTenantId("default");

        var taskRepo = mock(com.nocobase.workflow.WorkflowTaskRepository.class);
        when(taskRepo.findById(taskId)).thenReturn(java.util.Optional.of(task));
        var instanceRepo = mock(com.nocobase.workflow.WorkflowInstanceRepository.class);
        WorkflowInstanceEntity inst = new WorkflowInstanceEntity();
        inst.setId(task.getInstanceId());
        inst.setTenantId("default");
        inst.setStatus(WorkflowInstanceEntity.Status.RUNNING);
        inst.setWorkflowId(UUID.randomUUID());
        inst.setCurrentNodeIndex(0);
        when(instanceRepo.findById(task.getInstanceId())).thenReturn(java.util.Optional.of(inst));
        var wfRepo = mock(com.nocobase.workflow.WorkflowRepository.class);
        var wf = new com.nocobase.workflow.WorkflowEntity();
        wf.setId(inst.getWorkflowId());
        wf.setNodesJson("[{\"id\":\"n1\",\"type\":\"approval\"},{\"id\":\"n2\",\"type\":\"end\"}]");
        wf.setEdgesJson("[{\"source\":\"n1\",\"target\":\"n2\"}]");
        when(wfRepo.findById(wf.getId())).thenReturn(java.util.Optional.of(wf));

        var engine = mock(com.nocobase.workflow.WorkflowEngine.class);
        when(engine.executeGraphFrom(any(), anyList(), anyList(), eq("n2"), any(), any()))
                .thenReturn(com.nocobase.workflow.WorkflowEngine.NodeResult.NEEDS_APPROVAL);

        WorkflowTaskService svc = new WorkflowTaskService(
                taskRepo, instanceRepo, wfRepo, engine,
                mock(com.nocobase.audit.AuditService.class), new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.nocobase.approval.ApprovalRequestRepository.class),
                mock(com.nocobase.approval.ApprovalCcRepository.class),
                mock(com.nocobase.notification.NotifyDispatcher.class));

        UUID adminId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(adminId.toString(), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {
            assertDoesNotThrow(() -> svc.approveTask("default", taskId, "管理员处理", adminId));
            // 验证续跑下一节点参数为 n2（而非错乱的游标+1）
            verify(engine).executeGraphFrom(eq(inst), anyList(), anyList(), eq("n2"), any(), any());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void crossTenantAdmin_cannotApproveOrRejectOtherTenantTask() {
        for (String action : List.of("approve", "reject")) {
            UUID taskId = UUID.randomUUID();
            UUID instanceId = UUID.randomUUID();
            WorkflowTaskEntity task = new WorkflowTaskEntity();
            task.setId(taskId);
            task.setInstanceId(instanceId);
            task.setAssignee(UUID.randomUUID());
            task.setStatus(WorkflowTaskEntity.Status.PENDING);
            task.setTenantId("tenant_A");

            var taskRepo = mock(com.nocobase.workflow.WorkflowTaskRepository.class);
            when(taskRepo.findById(taskId)).thenReturn(java.util.Optional.of(task));
            var audit = mock(com.nocobase.audit.AuditService.class);
            WorkflowTaskService svc = new WorkflowTaskService(
                    taskRepo, mock(com.nocobase.workflow.WorkflowInstanceRepository.class),
                    mock(com.nocobase.workflow.WorkflowRepository.class), null,
                    audit, new com.fasterxml.jackson.databind.ObjectMapper(),
                    mock(com.nocobase.approval.ApprovalRequestRepository.class),
                    mock(com.nocobase.approval.ApprovalCcRepository.class),
                    mock(com.nocobase.notification.NotifyDispatcher.class));

            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(UUID.randomUUID().toString(), "n/a",
                            List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
            try {
                UUID tenantBAdmin = UUID.randomUUID();
                ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                        () -> {
                            if ("approve".equals(action)) {
                                svc.approveTask("tenant_B", taskId, "跨租户审批", tenantBAdmin);
                            } else {
                                svc.rejectTask("tenant_B", taskId, "跨租户驳回", tenantBAdmin);
                            }
                        });
                assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode(), action);
                verify(taskRepo, never()).save(any());
                verify(audit, never()).log(any(), any(), any(), any(), any(), any(), any());
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }

    @Test
    void unauthenticatedNullOperator_isRejectedWith401() {
        UUID taskId = UUID.randomUUID();
        WorkflowTaskEntity task = new WorkflowTaskEntity();
        task.setId(taskId);
        task.setAssignee(UUID.randomUUID());
        task.setStatus(WorkflowTaskEntity.Status.PENDING);
        task.setTenantId("tenant_A");
        var taskRepo = mock(com.nocobase.workflow.WorkflowTaskRepository.class);
        when(taskRepo.findById(taskId)).thenReturn(java.util.Optional.of(task));
        WorkflowTaskService svc = new WorkflowTaskService(
                taskRepo, mock(com.nocobase.workflow.WorkflowInstanceRepository.class),
                mock(com.nocobase.workflow.WorkflowRepository.class), null,
                mock(com.nocobase.audit.AuditService.class), new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.nocobase.approval.ApprovalRequestRepository.class),
                mock(com.nocobase.approval.ApprovalCcRepository.class),
                mock(com.nocobase.notification.NotifyDispatcher.class));

        SecurityContextHolder.clearContext();
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> svc.approveTask("tenant_A", taskId, "匿名", null)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> svc.rejectTask("tenant_A", taskId, "匿名", null)).getStatusCode());
        verify(taskRepo, never()).save(any());
    }
}
