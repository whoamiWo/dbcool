package com.nocobase.automation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nocobase.automation.entity.AutomationExecutionEntity;
import com.nocobase.automation.entity.AutomationRuleEntity;
import com.nocobase.automation.repository.AutomationExecutionRepository;
import com.nocobase.automation.repository.AutomationRuleRepository;
import com.nocobase.meta.CollectionService;
import com.nocobase.notification.NotificationService;
import com.nocobase.notification.WebhookDispatcher;
import com.nocobase.workflow.handler.OutboundHttpClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.UUID;

/**
 * 自动化规则引擎 — 参考 Zapier / Make 设计。
 *
 * <p>核心流程:
 * <ol>
 *   <li>触发器(Trigger) 检测事件</li>
 *   <li>条件(Condition) 过滤</li>
 *   <li>动作(Action) 执行</li>
 * </ol>
 *
 * <p>触发器类型:
 * <ul>
 *   <li>RECORD_CREATE - 新记录创建</li>
 *   <li>RECORD_UPDATE - 记录更新</li>
 *   <li>RECORD_DELETE - 记录删除</li>
 *   <li>SCHEDULED - 定时触发</li>
 * </ul>
 *
 * <p>动作类型:
 * <ul>
 *   <li>NOTIFY - 发送通知</li>
 *   <li>UPDATE_RECORD - 更新记录</li>
 *   <li>CREATE_RECORD - 创建记录</li>
 *   <li>WEBHOOK - 调用外部 API</li>
 *   <li>SEND_EMAIL - 发送邮件</li>
 * </ul>
 */
@Service
public class AutomationRuleService {

    private static final Logger log = LoggerFactory.getLogger(AutomationRuleService.class);

    private final AutomationRuleRepository ruleRepository;
    private final AutomationExecutionRepository executionRepository;
    private final CollectionService collectionService;
    private final NotificationService notificationService;
    private final WebhookDispatcher webhookDispatcher;
    private final ObjectMapper objectMapper;
    private RestTemplate restTemplate;

    /** 生产/单测通用构造：默认使用严格出站策略的客户端。 */
    @org.springframework.beans.factory.annotation.Autowired
    public AutomationRuleService(
            AutomationRuleRepository ruleRepository,
            AutomationExecutionRepository executionRepository,
            CollectionService collectionService,
            NotificationService notificationService,
            WebhookDispatcher webhookDispatcher,
            ObjectMapper objectMapper
    ) {
        this(ruleRepository, executionRepository, collectionService, notificationService,
                webhookDispatcher, objectMapper, OutboundHttpClients.restTemplate(""));
    }

    /** 单测可注入自定义 RestTemplate；生产环境由 configureOutboundHttp 按统一策略重建。 */
    public AutomationRuleService(
            AutomationRuleRepository ruleRepository,
            AutomationExecutionRepository executionRepository,
            CollectionService collectionService,
            NotificationService notificationService,
            WebhookDispatcher webhookDispatcher,
            ObjectMapper objectMapper,
            RestTemplate restTemplate
    ) {
        this.ruleRepository = ruleRepository;
        this.executionRepository = executionRepository;
        this.collectionService = collectionService;
        this.notificationService = notificationService;
        this.webhookDispatcher = webhookDispatcher;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
    }

    /** 生产环境按统一出站策略重建客户端；单测注入的 mock 不会被覆盖。 */
    @org.springframework.beans.factory.annotation.Autowired
    void configureOutboundHttp(
            @org.springframework.beans.factory.annotation.Value("${app.outbound.allow-private-hosts:}")
            String allowPrivateHosts) {
        this.restTemplate = OutboundHttpClients.restTemplate(allowPrivateHosts);
    }

    /**
     * 创建自动化规则。
     */
    @Transactional
    public AutomationRuleEntity createRule(
            String name, String description, String collectionName,
            String triggerType, Map<String, Object> triggerConfig,
            List<Map<String, Object>> conditions,
            List<Map<String, Object>> actions,
            String tenantId, UUID createdBy) {
        
        AutomationRuleEntity rule = new AutomationRuleEntity();
        rule.setId(UUID.randomUUID());
        rule.setName(name);
        rule.setDescription(description);
        rule.setCollectionName(collectionName);
        rule.setTriggerType(triggerType);
        rule.setTriggerConfig(triggerConfig);
        rule.setConditions(conditions);
        rule.setActions(actions);
        rule.setEnabled(true);
        rule.setTenantId(tenantId);
        rule.setCreatedBy(createdBy);
        rule.setCreatedAt(Instant.now());
        rule.setUpdatedAt(Instant.now());
        
        return ruleRepository.save(rule);
    }

    /**
     * 更新自动化规则。
     */
    @Transactional
    public AutomationRuleEntity updateRule(UUID ruleId, String name, String description,
            List<Map<String, Object>> conditions, List<Map<String, Object>> actions, String tenantId) {
        AutomationRuleEntity rule = getRule(ruleId, tenantId);
        
        if (name != null) rule.setName(name);
        if (description != null) rule.setDescription(description);
        if (conditions != null) rule.setConditions(conditions);
        if (actions != null) rule.setActions(actions);
        rule.setUpdatedAt(Instant.now());
        
        return ruleRepository.save(rule);
    }

    /**
     * 启用/禁用规则。
     */
    @Transactional
    public AutomationRuleEntity toggleRule(UUID ruleId, boolean enabled, String tenantId) {
        AutomationRuleEntity rule = getRule(ruleId, tenantId);
        rule.setEnabled(enabled);
        rule.setUpdatedAt(Instant.now());
        return ruleRepository.save(rule);
    }

    /**
     * 删除规则。
     */
    @Transactional
    public void deleteRule(UUID ruleId, String tenantId) {
        AutomationRuleEntity rule = getRule(ruleId, tenantId);
        ruleRepository.delete(rule);
    }

    /**
     * 获取规则详情。
     */
    public AutomationRuleEntity getRule(UUID ruleId) {
        return ruleRepository.findById(ruleId)
                .orElseThrow(() -> new RuntimeException("规则不存在: " + ruleId));
    }

    /**
     * 获取租户下的规则详情。
     */
    public AutomationRuleEntity getRule(UUID ruleId, String tenantId) {
        return ruleRepository.findByIdAndTenantId(ruleId, tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "规则不存在或无权访问"));
    }

    /**
     * 列出租户的所有规则。
     */
    public List<AutomationRuleEntity> listRules(String tenantId) {
        return ruleRepository.findByTenantIdOrderByUpdatedAtDesc(tenantId);
    }

    /**
     * 手动触发规则执行。
     */
    @Transactional
    public AutomationExecutionEntity executeRule(UUID ruleId, Map<String, Object> triggerData, UUID triggeredBy, String tenantId) {
        AutomationRuleEntity rule = getRule(ruleId, tenantId);  // 使用租户限定版本
        
        if (!rule.getEnabled()) {
            throw new RuntimeException("规则已禁用");
        }
        
        // 评估条件
        if (!evaluateConditions(rule, triggerData)) {
            log.info("automation rule {} conditions not met, skipping", ruleId);
            return null;
        }
        
        // 执行动作
        AutomationExecutionEntity execution = executeActions(rule, triggerData, tenantId);
        
        // 更新统计
        rule.setExecutionCount(rule.getExecutionCount() + 1);
        rule.setLastExecutionAt(Instant.now());
        ruleRepository.save(rule);
        
        return execution;
    }

    /**
     * 评估条件列表 — ALL 条件必须满足。
     */
    private boolean evaluateConditions(AutomationRuleEntity rule, Map<String, Object> data) {
        List<Map<String, Object>> conditions = rule.getConditions();
        if (conditions == null || conditions.isEmpty()) return true;
        
        for (Map<String, Object> condition : conditions) {
            if (!evaluateCondition(condition, data)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 评估单个条件。
     */
    private boolean evaluateCondition(Map<String, Object> condition, Map<String, Object> data) {
        String field = (String) condition.get("field");
        String operator = (String) condition.getOrDefault("operator", "eq");
        Object expectedValue = condition.get("value");
        Object actualValue = data.get(field);
        
        if (actualValue == null) return false;
        
        return switch (operator) {
            case "eq" -> String.valueOf(actualValue).equals(String.valueOf(expectedValue));
            case "neq" -> !String.valueOf(actualValue).equals(String.valueOf(expectedValue));
            case "contains" -> String.valueOf(actualValue).contains(String.valueOf(expectedValue));
            case "gt" -> toDouble(actualValue) > toDouble(expectedValue);
            case "lt" -> toDouble(actualValue) < toDouble(expectedValue);
            case "gte" -> toDouble(actualValue) >= toDouble(expectedValue);
            case "lte" -> toDouble(actualValue) <= toDouble(expectedValue);
            case "in" -> {
                List<?> list = (List<?>) expectedValue;
                yield list != null && list.contains(actualValue);
            }
            default -> false;
        };
    }

    /**
     * 执行动作列表。
     */
    private AutomationExecutionEntity executeActions(AutomationRuleEntity rule, Map<String, Object> data, String tenantId) {
        List<Map<String, Object>> actions = rule.getActions();
        if (actions == null || actions.isEmpty()) return null;
        
        AutomationExecutionEntity execution = new AutomationExecutionEntity();
        execution.setId(UUID.randomUUID());
        execution.setRuleId(rule.getId());
        execution.setRecordId((String) data.get("recordId"));
        execution.setStatus("SUCCESS");
        execution.setTriggeredBy(null);
        execution.setCreatedAt(Instant.now());
        
        StringBuilder errorMsg = new StringBuilder();
        long startTime = System.currentTimeMillis();
        
        for (Map<String, Object> action : actions) {
            String actionType = (String) action.get("type");
            try {
                executeAction(tenantId, action, data, rule);
            } catch (Exception e) {
                errorMsg.append(actionType).append(": ").append(e.getMessage()).append("; ");
                execution.setStatus("FAILED");
            }
        }
        
        long duration = System.currentTimeMillis() - startTime;
        execution.setExecutionTimeMs(duration);
        if (errorMsg.length() > 0) {
            execution.setErrorMessage(errorMsg.toString());
        }
        
        executionRepository.save(execution);
        return execution;
    }

    /**
     * 执行单个动作。
     */
    private void executeAction(String tenantId, Map<String, Object> action, Map<String, Object> data, AutomationRuleEntity rule) {
        String actionType = (String) action.get("type");
        
        switch (actionType) {
            case "NOTIFY" -> executeNotify(tenantId, action, data);
            case "UPDATE_RECORD" -> executeUpdateRecord(tenantId, action, data, rule);
            case "CREATE_RECORD" -> executeCreateRecord(tenantId, action, data, rule);
            case "WEBHOOK" -> executeWebhook(action, data);
            default -> throw new IllegalArgumentException("未知动作类型: " + actionType);
        }
    }

    /**
     * 执行完整自动化规则（供 AutomationTriggerListener 调用）。
     */
    @Transactional
    public void executeRule(AutomationRuleEntity rule, Map<String, Object> data,
                            String recordId, UUID userId, String tenantId) {
        long startTime = System.currentTimeMillis();
        AutomationExecutionEntity execution = new AutomationExecutionEntity();
        execution.setId(UUID.randomUUID());
        execution.setRuleId(rule.getId());
        execution.setRecordId(recordId);
        execution.setStatus("RUNNING");
        execution.setTriggeredBy(userId);
        execution.setCreatedAt(Instant.now());
        executionRepository.save(execution);

        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> actions = (List<Map<String, Object>>) rule.getActions();
            if (actions != null) {
                for (Map<String, Object> action : actions) {
                    executeAction(tenantId, action, data, rule);
                }
            }
            execution.setStatus("SUCCESS");
            execution.setExecutionTimeMs(System.currentTimeMillis() - startTime);
        } catch (Exception e) {
            execution.setStatus("FAILED");
            execution.setErrorMessage(e.getMessage());
            execution.setExecutionTimeMs(System.currentTimeMillis() - startTime);
            log.warn("[AUTOMATION EXECUTE] ruleId={} failed: {}", rule.getId(), e.getMessage());
        }
        executionRepository.save(execution);
    }

    private void executeNotify(String tenantId, Map<String, Object> action, Map<String, Object> data) {
        String message = (String) action.get("message");
        String recipient = (String) action.get("recipient");
        Map<String, Object> payload = new HashMap<>();
        payload.put("message", message);
        payload.put("source", "automation");
        payload.put("data", data);
        try {
            notificationService.fire(tenantId, "automation.notify",
                    recipient != null ? recipient : "all", payload);
            log.info("[AUTOMATION NOTIFY] sent to={}", recipient);
        } catch (Exception e) {
            log.warn("[AUTOMATION NOTIFY] failed: {}", e.getMessage());
        }
    }

    private void executeUpdateRecord(String tenantId, Map<String, Object> action, Map<String, Object> data, AutomationRuleEntity rule) {
        String recordId = (String) data.get("recordId");
        Map<String, Object> updates = (Map<String, Object>) action.get("updates");
        if (recordId != null && updates != null) {
            try {
                if (rule.getCreatedBy() == null) {
                    collectionService.updateRecord(rule.getCollectionName(), recordId, updates,
                            tenantId);
                } else {
                    collectionService.updateRecord(rule.getCollectionName(), recordId, updates,
                            tenantId, rule.getCreatedBy());
                }
                log.info("[AUTOMATION UPDATE_RECORD] recordId={}", recordId);
            } catch (Exception e) {
                log.warn("[AUTOMATION UPDATE_RECORD] failed: {}", e.getMessage());
            }
        }
    }

    private void executeCreateRecord(String tenantId, Map<String, Object> action, Map<String, Object> data, AutomationRuleEntity rule) {
        String collectionName = (String) action.get("collection");
        Map<String, Object> fields = (Map<String, Object>) action.get("fields");
        if (collectionName != null && fields != null) {
            try {
                // D20：自动化创建的记录归属到规则创建者（无创建者时保持旧签名）
                UUID newId = rule.getCreatedBy() == null
                        ? collectionService.insertRecord(collectionName, fields, tenantId)
                        : collectionService.insertRecord(collectionName, fields, tenantId,
                                rule.getCreatedBy());
                log.info("[AUTOMATION CREATE_RECORD] collection={}, newId={}", collectionName, newId);
            } catch (Exception e) {
                log.warn("[AUTOMATION CREATE_RECORD] failed: {}", e.getMessage());
            }
        }
    }

    private void executeWebhook(Map<String, Object> action, Map<String, Object> data) {
        String url = (String) action.get("url");
        if (url != null && !url.isBlank()) {
            try {
                sendWebhookDirect(url, data);
                log.info("[AUTOMATION WEBHOOK] url={}", url);
            } catch (Exception e) {
                log.warn("[AUTOMATION WEBHOOK] failed: {}", e.getMessage());
            }
        }
    }

    private void sendWebhookDirect(String url, Map<String, Object> data) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String json = mapper.writeValueAsString(data);
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Type", "application/json");
        ResponseEntity<String> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(json, headers), String.class);
        if (resp.getStatusCode().value() < 200 || resp.getStatusCode().value() >= 300) {
            throw new RuntimeException("webhook failed: HTTP " + resp.getStatusCode().value());
        }
    }

    private double toDouble(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(o.toString()); } catch (Exception e) { return 0; }
    }

    /**
     * 获取规则执行历史。
     */
    public List<AutomationExecutionEntity> listExecutions(UUID ruleId, String tenantId) {
        // 归属校验:执行记录实体无 tenantId 字段,通过父实体(rule)间接隔离
        getRule(ruleId, tenantId);
        return executionRepository.findByRuleIdOrderByCreatedAtDesc(ruleId);
    }
}
