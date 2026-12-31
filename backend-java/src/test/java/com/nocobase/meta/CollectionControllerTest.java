package com.nocobase.meta;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nocobase.acl.RowAclService;
import com.nocobase.auth.AclEnforcer;
import com.nocobase.auth.AclPolicyEntity;
import com.nocobase.auth.JwtAuthFilter.AuthenticatedUser;
import com.nocobase.auth.RoleRepository;
import com.nocobase.audit.AuditService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.web.server.ResponseStatusException;

/**
 * CollectionController 单测(Week 28).
 * 覆盖 15+ endpoints(create / list / get / update / delete / fields / records / csv).
 */
class CollectionControllerTest {

    private CollectionService service;
    private AsyncMigrationService migrationService;
    private MigrationJobRepository jobRepository;
    private AclEnforcer aclEnforcer;
    private AuditService auditService;
    private RowAclService rowAclService;
    private RoleRepository roleRepository;
    private RelationResolver relationResolver;
    private CollectionController controller;
    private ObjectMapper json = new ObjectMapper();

    private AuthenticatedUser testUser;

    @BeforeEach
    void setUp() {
        service = mock(CollectionService.class);
        migrationService = mock(AsyncMigrationService.class);
        jobRepository = mock(MigrationJobRepository.class);
        aclEnforcer = mock(AclEnforcer.class);
        auditService = mock(AuditService.class);
        rowAclService = mock(RowAclService.class);
        roleRepository = mock(RoleRepository.class);
        // Week 41 D2:关联字段展开器 mock(默认 no-op;具体测试可定制)
        relationResolver = mock(RelationResolver.class);
        // Week 41 D4a:事件发布器 mock(用于不触发实际监听器)
        org.springframework.context.ApplicationEventPublisher eventPublisher =
                mock(org.springframework.context.ApplicationEventPublisher.class);

        // PHASE10: 新增 exportFileService 依赖（Excel/PDF 导出编排）
        controller = new CollectionController(service, migrationService, jobRepository,
                aclEnforcer, auditService, rowAclService, roleRepository, eventPublisher,
                relationResolver, mock(JsonSchemaImporter.class),
                mock(com.nocobase.export.ExportFileService.class));

        // 默认 ACL 全通过、ROW ACL 全允许
        doNothing().when(aclEnforcer).assertCan(any(), anyString(), anyString(), any());
        doNothing().when(aclEnforcer).assertCanWriteFields(any(), anyString(), anyString(), any(), any());
        when(aclEnforcer.filterRecord(any(), anyString(), anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(3));
        when(aclEnforcer.resolveDataScopePlan(any(), anyString(), anyString()))
                .thenReturn(new com.nocobase.auth.AclEnforcer.DataScopePlan(null, false));
        when(aclEnforcer.resolveScopePlan(any(), anyString()))
                .thenReturn(new com.nocobase.auth.AclEnforcer.ScopePlan(
                        com.nocobase.auth.AclEnforcer.ScopeKind.ALL, null, null, false));
        when(aclEnforcer.filterInScope(any(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(aclEnforcer.filterRecordsByDataScope(any(), anyString(), anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(3));
        // T1.3：默认无数据范围下推（走既有内存路径），具体用例可覆盖
        when(aclEnforcer.resolveDataScopePlan(any(), anyString(), anyString()))
                .thenReturn(new AclEnforcer.DataScopePlan(null, false));
        when(rowAclService.hasPolicies(anyString(), anyString(), anyString())).thenReturn(false);
        when(rowAclService.filterReadable(anyString(), anyString(), any(), any()))
                .thenAnswer(inv -> inv.getArgument(2));
        when(rowAclService.evaluateRead(anyString(), anyString(), any(), any())).thenReturn(true);
        when(rowAclService.evaluateUpdate(anyString(), anyString(), any(), any())).thenReturn(true);
        when(rowAclService.evaluateDelete(anyString(), anyString(), any(), any())).thenReturn(true);
        when(roleRepository.findRoleNamesByUserId(any(), anyString())).thenReturn(List.of("admin"));

        testUser = new AuthenticatedUser(
                UUID.randomUUID(), "alice", "tenant_default");
        SecurityContextHolder.setContext(new SecurityContextImpl(
                new UsernamePasswordAuthenticationToken(testUser, "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_USER")))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private CollectionMetaEntity makeMeta(String name) {
        CollectionMetaEntity m = new CollectionMetaEntity();
        m.setId(UUID.randomUUID());
        m.setName(name);
        m.setTitle(name);
        m.setDescription("");
        m.setFieldsJson("[{\"name\":\"x\",\"type\":\"text\"}]");
        m.setTenantId("tenant_default");
        m.setCreatedAt(Instant.now());
        m.setCreatedBy(testUser.userId());
        return m;
    }

    // ============ Collection CRUD ============

    @Test
    void create_returns201() {
        when(service.create(anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn(makeMeta("posts"));

        ResponseEntity<Map<String, Object>> resp = controller.create(
                new CollectionController.CreateCollectionRequest(
                        "posts", "Posts", "blog posts", List.of()),
                testUser);

        assertEquals(HttpStatus.CREATED, resp.getStatusCode());
        assertEquals(0, resp.getBody().get("code"));
        assertNotNull(resp.getBody().get("data"));
    }

    @Test
    void list_returnsAllCollections() {
        when(service.list("tenant_default")).thenReturn(List.of(makeMeta("a"), makeMeta("b")));

        Map<String, Object> resp = controller.list(testUser);

        assertEquals(0, resp.get("code"));
        assertEquals(2, ((List<?>) resp.get("data")).size());
    }

    @Test
    void get_includesParsedFields() {
        CollectionMetaEntity meta = makeMeta("posts");
        when(service.get("posts", "tenant_default")).thenReturn(meta);
        when(service.parseFields(meta)).thenReturn(List.of(
                new FieldDef("x", "text", false, "X", null)));

        Map<String, Object> resp = controller.get("posts", testUser);

        assertEquals(0, resp.get("code"));
        @SuppressWarnings("unchecked")
        Map<String, Object> dto = (Map<String, Object>) resp.get("data");
        assertEquals("posts", dto.get("name"));
        assertEquals(1, ((List<?>) dto.get("fields")).size());
    }

    @Test
    void update_returnsUpdatedMeta() {
        when(service.updateMeta("posts", "New", "d", "tenant_default"))
                .thenReturn(makeMeta("posts"));

        Map<String, Object> resp = controller.update("posts",
                new CollectionController.UpdateCollectionRequest("New", "d"), testUser);

        assertEquals(0, resp.get("code"));
    }

    @Test
    void delete_crossTenant_returns403() {
        // Week 41 B3:controller 直接调 service.deleteMeta,跨租户校验在 service 内
        // 模拟 service.deleteMeta 抛 FORBIDDEN
        when(service.deleteMeta(eq("posts"), eq(testUser.tenantId())))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权删除该 collection"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.delete("posts", testUser));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void delete_sameTenant_succeeds() {
        when(service.get("posts", "tenant_default")).thenReturn(makeMeta("posts"));
        // Week 41 B3:deleteMeta 需要 mock 返回成功
        when(service.deleteMeta(eq("posts"), eq(testUser.tenantId()))).thenReturn(true);

        Map<String, Object> resp = controller.delete("posts", testUser);

        assertEquals(0, resp.get("code"));
        assertEquals("deleted", resp.get("message"));
    }

    // ============ Fields ============

    @Test
    void addField_async_returns202() {
        UUID jobId = UUID.randomUUID();
        when(service.addField(eq("posts"), any(), eq("tenant_default"), any()))
                .thenReturn(jobId);

        ResponseEntity<Map<String, Object>> resp = controller.addField(
                "posts", new FieldDef("title", "text", false, "T", null), testUser);

        assertEquals(HttpStatus.ACCEPTED, resp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertEquals(true, data.get("async"));
        assertEquals(jobId.toString(), data.get("job_id"));
    }

    @Test
    void addField_sync_returns200() {
        when(service.addField(eq("posts"), any(), eq("tenant_default"), any()))
                .thenReturn(null);  // null = sync success

        ResponseEntity<Map<String, Object>> resp = controller.addField(
                "posts", new FieldDef("title", "text", false, "T", null), testUser);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertEquals(false, data.get("async"));
    }

    @Test
    void removeField_returns202WithJobId() {
        UUID jobId = UUID.randomUUID();
        when(service.removeField("posts", "old_field", "tenant_default", testUser.userId()))
                .thenReturn(jobId);

        ResponseEntity<Map<String, Object>> resp = controller.removeField(
                "posts", "old_field", testUser);

        assertEquals(HttpStatus.ACCEPTED, resp.getStatusCode());
    }

    @Test
    void renameField_returns202WithJobId() {
        UUID jobId = UUID.randomUUID();
        when(service.renameField("posts", "old", "new", "tenant_default", testUser.userId()))
                .thenReturn(jobId);

        ResponseEntity<Map<String, Object>> resp = controller.renameField("posts", "old",
                new CollectionController.RenameFieldRequest("new"), testUser);

        assertEquals(HttpStatus.ACCEPTED, resp.getStatusCode());
    }

    // ============ getJob ============

    @Test
    void getJob_returnsJob() {
        UUID jobId = UUID.randomUUID();
        MigrationJobEntity job = new MigrationJobEntity();
        job.setId(jobId);
        job.setCollectionName("posts");
        job.setOperation(MigrationJobEntity.Operation.ADD_FIELD);
        job.setStatus(MigrationJobEntity.Status.RUNNING);
        job.setTenantId("tenant_default");
        job.setCreatedAt(Instant.now());
        job.setStartedAt(Instant.now());
        job.setFinishedAt(Instant.now());
        when(migrationService.getJob(jobId)).thenReturn(job);

        Map<String, Object> resp = controller.getJob(jobId, testUser);

        assertEquals(0, resp.get("code"));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.get("data");
        assertEquals("RUNNING", data.get("status"));
    }

    @Test
    void getJob_notFound_returns404() {
        UUID jobId = UUID.randomUUID();
        when(migrationService.getJob(jobId)).thenReturn(null);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.getJob(jobId, testUser));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    /**
     * 多租户隔离:getJob 此前无鉴权也无租户校验,
     * 拿到 jobId 即可读取他租户的迁移任务详情与错误信息(越权读取)。
     */
    @Test
    void getJob_otherTenant_returns403() {
        UUID jobId = UUID.randomUUID();
        MigrationJobEntity job = new MigrationJobEntity();
        job.setId(jobId);
        job.setTenantId("other-tenant");
        job.setStatus(MigrationJobEntity.Status.RUNNING);
        job.setCreatedAt(Instant.now());
        when(migrationService.getJob(jobId)).thenReturn(job);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.getJob(jobId, testUser));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void getJob_unauthenticated_returns401() {
        UUID jobId = UUID.randomUUID();
        MigrationJobEntity job = new MigrationJobEntity();
        job.setId(jobId);
        job.setTenantId("tenant_default");
        job.setCreatedAt(Instant.now());
        when(migrationService.getJob(jobId)).thenReturn(job);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.getJob(jobId, null));
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }

    // ============ Records ============

    @Test
    void createRecord_returns201AndAudit() {
        UUID id = UUID.randomUUID();
        when(service.insertRecord(eq("posts"), any(), eq("tenant_default"), any())).thenReturn(id);

        ResponseEntity<Map<String, Object>> resp = controller.createRecord("posts",
                Map.of("title", "Hi"), testUser);

        assertEquals(HttpStatus.CREATED, resp.getStatusCode());
        verify(auditService).log(eq("tenant_default"), eq(testUser.userId()),
                eq("alice"), eq("CREATE"), eq("posts"), eq(id.toString()), any());
    }

    @Test
    void listRecords_withFilter_returnsServiceResult() {
        when(service.listRecords(eq("posts"), eq("tenant_default"), eq(50),
                any(), any())).thenReturn(List.of(Map.of("title", "A")));

        Map<String, Object> resp = controller.listRecords("posts", 50, null, null, testUser);

        assertEquals(0, resp.get("code"));
        assertEquals(1, ((List<?>) resp.get("data")).size());
    }

    @Test
    void listRecords_withComplexFilter_parsesCorrectly() {
        when(service.listRecords(eq("posts"), eq("tenant_default"), eq(50),
                any(), any())).thenReturn(List.of());

        // filter=name:contains:Al,age:gt:20,email:empty
        controller.listRecords("posts", 50, null,
                "name:contains:Al,age:gt:20,email:empty", testUser);

        ArgumentCaptor<List<CollectionService.FilterRule>> cap =
                ArgumentCaptor.forClass(List.class);
        verify(service).listRecords(eq("posts"), eq("tenant_default"), eq(50),
                any(), cap.capture());
        List<CollectionService.FilterRule> rules = cap.getValue();
        assertEquals(3, rules.size());
        assertEquals("contains", rules.get(0).op());
        assertEquals("gt", rules.get(1).op());
        assertEquals("empty", rules.get(2).op());
    }

    @Test
    void listRecords_invalidFilterSkipped_parsesValid() {
        when(service.listRecords(eq("posts"), eq("tenant_default"), anyInt(),
                any(), any())).thenReturn(List.of());

        // 非法 op:invalid + 合法 eq:Alice
        controller.listRecords("posts", 50, null, "op:invalid:x,name:eq:Alice", testUser);

        ArgumentCaptor<List<CollectionService.FilterRule>> cap =
                ArgumentCaptor.forClass(List.class);
        verify(service).listRecords(eq("posts"), eq("tenant_default"), anyInt(),
                any(), cap.capture());
        // 只有 eq:Alice 通过
        assertEquals(1, cap.getValue().size());
        assertEquals("name", cap.getValue().get(0).field());
    }

    @Test
    void listRecordsPage_searchesSortsAndTraversesBeyondFirstBatch() {
        CollectionMetaEntity meta = makeMeta("posts");
        when(service.get("posts", "tenant_default")).thenReturn(meta);
        when(service.parseFields(meta)).thenReturn(List.of(
                new FieldDef("name", "text", false, "Name", null)));
        List<Map<String, Object>> first = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            first.add(new java.util.HashMap<>(Map.of("id", String.format("%04d", i),
                    "name", i == 499 ? "Match first" : "other", "created_at", "2026-01-01T00:00:00Z")));
        }
        when(service.listRecordsPageAfter(eq("posts"), eq("tenant_default"), eq(null), eq(500), eq(null), eq(List.of())))
                .thenReturn(first);
        when(service.listRecordsPageAfter(eq("posts"), eq("tenant_default"),
                eq("2026-01-01T00:00:00Z|0499"), eq(500), eq(null), eq(List.of())))
                .thenReturn(List.of(new java.util.HashMap<>(Map.of(
                        "id", "0500", "name", "Match second", "created_at", "2026-01-01T00:00:00Z"))));
        when(service.matchFilter(any(), any())).thenReturn(true);

        Map<String, Object> resp = controller.listRecordsPage("posts", 1, 1, "match", "-name", null, testUser);

        assertEquals(1, ((List<?>) resp.get("data")).size());
        assertEquals("Match second", ((List<Map<String, Object>>) resp.get("data")).get(0).get("name"));
        assertEquals(true, resp.get("hasNext"));
        assertEquals(2, resp.get("total"));
    }

    @Test
    void listRecordsPage_appliesRowAclBeforePaginationAndHidesFieldsAfterMatch() {
        CollectionMetaEntity meta = makeMeta("posts");
        when(service.get("posts", "tenant_default")).thenReturn(meta);
        when(service.parseFields(meta)).thenReturn(List.of(
                new FieldDef("name", "text", false, "Name", null)));
        List<Map<String, Object>> batch = new ArrayList<>();
        batch.add(new java.util.HashMap<>(Map.of("id", "r1", "name", "secret", "created_at", "2026-01-02T00:00:00Z")));
        batch.add(new java.util.HashMap<>(Map.of("id", "r2", "name", "public", "created_at", "2026-01-01T00:00:00Z")));
        when(service.listRecordsPageAfter(eq("posts"), eq("tenant_default"), eq(null), eq(500), eq(null), eq(List.of())))
                .thenReturn(batch);
        when(rowAclService.filterReadable(anyString(), anyString(), any(), any()))
                .thenAnswer(inv -> ((List<Map<String, Object>>) inv.getArgument(2)).stream()
                        .filter(r -> "public".equals(r.get("name"))).toList());

        Map<String, Object> resp = controller.listRecordsPage("posts", 1, 20, null, null, null, testUser);

        assertEquals(1, ((List<?>) resp.get("data")).size());
        assertEquals("public", ((List<Map<String, Object>>) resp.get("data")).get(0).get("name"));
        assertEquals(false, resp.get("hasNext"));
        assertEquals(1, resp.get("total"));
    }

    @Test
    void listRecordsPage_rejectsUndeclaredSortField() {
        CollectionMetaEntity meta = makeMeta("posts");
        when(service.get("posts", "tenant_default")).thenReturn(meta);
        when(service.parseFields(meta)).thenReturn(List.of(
                new FieldDef("name", "text", false, "Name", null)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.listRecordsPage("posts", 1, 20, null, "salary", null, testUser));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void listRecordsPage_sortsNumbersNumericallyAndRejectsHiddenFieldSideChannels() {
        CollectionMetaEntity meta = makeMeta("posts");
        when(service.get("posts", "tenant_default")).thenReturn(meta);
        when(service.parseFields(meta)).thenReturn(List.of(
                new FieldDef("amount", "number", false, "Amount", null),
                new FieldDef("secret", "text", false, "Secret", null)));
        when(aclEnforcer.filterReadableFields(any(), anyString(), eq("posts")))
                .thenReturn(java.util.Set.of("secret"));
        List<Map<String, Object>> batch = new ArrayList<>();
        batch.add(new java.util.HashMap<>(Map.of("id", "00000000-0000-0000-0000-000000000001",
                "amount", "10", "secret", "topsecret", "created_at", "2026-01-01T00:00:00Z")));
        batch.add(new java.util.HashMap<>(Map.of("id", "00000000-0000-0000-0000-000000000002",
                "amount", "2", "secret", "other", "created_at", "2026-01-01T00:00:00Z")));
        when(service.listRecordsPageAfter(eq("posts"), eq("tenant_default"), eq(null), eq(500), eq(null), eq(List.of())))
                .thenReturn(batch);
        when(aclEnforcer.filterRecord(any(), anyString(), anyString(), any())).thenAnswer(inv -> {
            Map<String, Object> copy = new java.util.HashMap<>(inv.getArgument(3));
            copy.remove("secret");
            return copy;
        });

        Map<String, Object> resp = controller.listRecordsPage("posts", 1, 20, null, "amount", null, testUser);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) resp.get("data");
        assertEquals("2", rows.get(0).get("amount"));
        assertEquals("10", rows.get(1).get("amount"));
        assertTrue(rows.get(0).get("secret") == null);

        Map<String, Object> keywordHidden = controller.listRecordsPage(
                "posts", 1, 20, "topsecret", null, null, testUser);
        assertEquals(0, keywordHidden.get("total"));

        ResponseStatusException sortHidden = assertThrows(ResponseStatusException.class,
                () -> controller.listRecordsPage("posts", 1, 20, null, "secret", null, testUser));
        assertEquals(HttpStatus.BAD_REQUEST, sortHidden.getStatusCode());

        ResponseStatusException filterHidden = assertThrows(ResponseStatusException.class,
                () -> controller.listRecordsPage("posts", 1, 20, null, null, "secret:eq:topsecret", testUser));
        assertEquals(HttpStatus.BAD_REQUEST, filterHidden.getStatusCode());
    }

    @Test
    void getRecord_returnsRecord() {
        Map<String, Object> record = Map.of("id", "rec-1", "title", "Hello");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(record);

        Map<String, Object> resp = controller.getRecord("posts", "rec-1", testUser);

        assertEquals(0, resp.get("code"));
    }

    @Test
    void getRecord_rowAclDeny_returns404() {
        Map<String, Object> record = Map.of("id", "rec-1");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(record);
        when(rowAclService.evaluateRead(anyString(), anyString(), any(), any())).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.getRecord("posts", "rec-1", testUser));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void updateRecord_succeedsAndAudits() {
        Map<String, Object> existing = Map.of("id", "rec-1", "title", "Old");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(existing);
        when(service.updateRecord(eq("posts"), eq("rec-1"), any(), eq("tenant_default"), any()))
                .thenReturn(true);

        Map<String, Object> resp = controller.updateRecord("posts", "rec-1",
                Map.of("title", "New"), testUser);

        assertEquals(0, resp.get("code"));
        verify(auditService).log(eq("tenant_default"), eq(testUser.userId()),
                eq("alice"), eq("UPDATE"), eq("posts"), eq("rec-1"), any());
    }

    @Test
    void updateRecord_notFound_returns404() {
        Map<String, Object> existing = Map.of("id", "rec-1");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(existing);
        when(service.updateRecord(anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.updateRecord("posts", "rec-1",
                        Map.of("title", "New"), testUser));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void updateRecord_rowAclDeny_returns404() {
        Map<String, Object> existing = Map.of("id", "rec-1");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(existing);
        when(rowAclService.evaluateUpdate(anyString(), anyString(), any(), any()))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.updateRecord("posts", "rec-1",
                        Map.of("title", "New"), testUser));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void deleteRecord_succeedsAndAudits() {
        Map<String, Object> existing = Map.of("id", "rec-1");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(existing);
        // PHASE125:删除端点改走带操作者的重载(以便写 DELETE 版本),stub 需同步为 4 参
        when(service.deleteRecord(eq("posts"), eq("rec-1"), eq("tenant_default"), any()))
                .thenReturn(true);

        Map<String, Object> resp = controller.deleteRecord("posts", "rec-1", testUser);

        assertEquals(0, resp.get("code"));
        verify(auditService).log(eq("tenant_default"), eq(testUser.userId()),
                eq("alice"), eq("DELETE"), eq("posts"), eq("rec-1"), eq(existing));
    }

    @Test
    void deleteRecord_notFound_returns404() {
        Map<String, Object> existing = Map.of("id", "rec-1");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(existing);
        when(service.deleteRecord(anyString(), anyString(), anyString(), any())).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.deleteRecord("posts", "rec-1", testUser));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    void deleteRecord_rowAclDeny_returns403() {
        Map<String, Object> existing = Map.of("id", "rec-1");
        when(service.getRecord("posts", "rec-1", "tenant_default")).thenReturn(existing);
        when(rowAclService.evaluateDelete(anyString(), anyString(), any(), any()))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.deleteRecord("posts", "rec-1", testUser));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    // ============ CSV ============

    @Test
    void exportCsv_returnsCsvBody() {
        CollectionMetaEntity meta = makeMeta("posts");
        meta.setFieldsJson("[{\"name\":\"title\"}]");
        when(service.get("posts", "tenant_default")).thenReturn(meta);
        when(service.listRecords("posts", "tenant_default", 1000))
                .thenReturn(List.of(Map.of("title", "Hello, World")));

        ResponseEntity<String> resp = controller.exportCsv("posts", 1000, testUser);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertTrue(resp.getBody().contains("title"));
        assertTrue(resp.getBody().contains("\"Hello, World\""));  // CSV escape
    }

    @Test
    void importCsv_succeedsAndCountsRows() {
        String csv = "title,body\nHello,World\nFoo,Bar\n";
        MockMultipartFile file = new MockMultipartFile("file", "data.csv",
                "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        when(service.insertRecord(eq("posts"), any(), eq("tenant_default"), any()))
                .thenReturn(UUID.randomUUID());

        Map<String, Object> resp = controller.importCsv("posts", file, testUser);

        assertEquals(0, resp.get("code"));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.get("data");
        assertEquals(2, data.get("total"));
        assertEquals(2, data.get("success"));
        assertEquals(0, data.get("failed"));
    }

    @Test
    void importCsv_emptyFile_returns400() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.csv",
                "text/csv", new byte[0]);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.importCsv("posts", file, testUser));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void importCsv_blankHeader_returns400() {
        MockMultipartFile file = new MockMultipartFile("file", "bad.csv",
                "text/csv", "\n".getBytes(StandardCharsets.UTF_8));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.importCsv("posts", file, testUser));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void importCsv_someRowsFail_recordsErrors() {
        String csv = "title,body\nFoo,Bar\nBad,Row\n";
        MockMultipartFile file = new MockMultipartFile("file", "data.csv",
                "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        // 第一次调用成功,第二次失败
        when(service.insertRecord(eq("posts"), any(), eq("tenant_default"), any()))
                .thenReturn(UUID.randomUUID())
                .thenThrow(new RuntimeException("validation failed"));

        Map<String, Object> resp = controller.importCsv("posts", file, testUser);

        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.get("data");
        assertEquals(2, data.get("total"));
        assertEquals(1, data.get("success"));
        assertEquals(1, data.get("failed"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> errors = (List<Map<String, Object>>) data.get("errors");
        assertEquals(1, errors.size());
        assertEquals(3, errors.get(0).get("row"));  // row 3 (header + 2 rows, last fails)
    }

    // ============ P1 批量编辑 ============

    /** P1:批量插入多条记录，每条都触发字段级权限检查 */
    @Test
    void batchCreate_records_fieldCheckedAndAudited() {
        List<Map<String, Object>> records = List.of(
                Map.of("title", "A"), Map.of("title", "B")
        );
        when(service.batchInsert(eq("posts"), eq(records), eq("tenant_default"), any()))
                .thenReturn(2);

        Map<String, Object> resp = controller.batchCreateRecords("posts", records, testUser);

        assertEquals(0, resp.get("code"));
        assertEquals(Map.of("created", 2), resp.get("data"));
        verify(aclEnforcer, times(2)).assertCanWriteFields(
                eq(testUser.userId()), eq("tenant_default"), eq("posts"), any(),
                eq(com.nocobase.auth.AclPolicyEntity.Action.CREATE));
        verify(auditService).log(eq("tenant_default"), eq(testUser.userId()),
                eq("alice"), eq("BATCH_CREATE"), eq("posts"), anyString(), any());
    }

    /** P1:批量插入空列表应抛 400 */
    @Test
    void batchCreate_emptyList_throwsBadRequest() {
        assertThrows(ResponseStatusException.class,
                () -> controller.batchCreateRecords("posts", List.of(), testUser));
    }

    /** P1:批量更新多条记录，每条都触发字段级权限检查 */
    @Test
    void batchUpdate_items_fieldCheckedAndAudited() {
        List<CollectionService.BatchUpdateItem> items = List.of(
                new CollectionService.BatchUpdateItem("u1", Map.of("views", 10)),
                new CollectionService.BatchUpdateItem("u2", Map.of("views", 20))
        );
        when(service.batchUpdate(eq("posts"), eq(items), eq("tenant_default"), any()))
                .thenReturn(List.of("u1", "u2"));

        Map<String, Object> resp = controller.batchUpdateRecords("posts", items, testUser);

        assertEquals(0, resp.get("code"));
        assertEquals(Map.of("updated", List.of("u1", "u2"), "count", 2), resp.get("data"));
        verify(aclEnforcer, times(2)).assertCanWriteFields(
                eq(testUser.userId()), eq("tenant_default"), eq("posts"), any(),
                eq(com.nocobase.auth.AclPolicyEntity.Action.UPDATE));
    }

    /** P1:批量更新空列表应抛 400 */
    @Test
    void batchUpdate_emptyList_throwsBadRequest() {
        assertThrows(ResponseStatusException.class,
                () -> controller.batchUpdateRecords("posts", List.of(), testUser));
    }

    /** P1:批量删除多条记录 */
    @Test
    void batchDelete_ids_deletedAndAudited() {
        List<String> ids = List.of("u1", "u2", "u3");
        when(service.batchDelete(eq("posts"), eq(ids), eq("tenant_default"), any())).thenReturn(3);

        Map<String, Object> resp = controller.batchDeleteRecords("posts", ids, testUser);

        assertEquals(0, resp.get("code"));
        assertEquals(Map.of("deleted", 3), resp.get("data"));
        verify(auditService).log(eq("tenant_default"), eq(testUser.userId()),
                eq("alice"), eq("BATCH_DELETE"), eq("posts"), anyString(), any());
    }

    /** P1:批量删除空列表应抛 400 */
    @Test
    void batchDelete_emptyList_throwsBadRequest() {
        assertThrows(ResponseStatusException.class,
                () -> controller.batchDeleteRecords("posts", List.of(), testUser));
    }
}
