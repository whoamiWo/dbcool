package com.nocobase.realtime;

import com.nocobase.auth.AclEnforcer;
import com.nocobase.auth.AclPolicyEntity;
import com.nocobase.wiki.WikiPageService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 协同文档（docId = wiki 页面 id）的文档级授权。
 *
 * <p>STOMP 协同通道与 {@code /api/crdt/*} 此前只校验了登录态，docId 完全由客户端
 * 提供：任意登录用户只要拿到他人的页面 id，就能 join 房间拿到该文档的完整初始
 * 状态，或用 update 覆盖内容。/topic 的租户段只按订阅者自身租户拼接，无法拦住
 * 这类访问。
 *
 * <p>此处复用 REST 页面接口的两道校验：租户归属（{@link WikiPageService#get}
 * 跨租户抛 404）与 {@code wiki_page} 的 ACTION 策略。
 */
@Component
public class CollabDocGuard {

    private static final Logger log = LoggerFactory.getLogger(CollabDocGuard.class);
    private static final String COLLECTION = "wiki_page";

    private final WikiPageService wikiPageService;
    private final AclEnforcer aclEnforcer;

    public CollabDocGuard(WikiPageService wikiPageService, AclEnforcer aclEnforcer) {
        this.wikiPageService = wikiPageService;
        this.aclEnforcer = aclEnforcer;
    }

    /** 是否有权读取该协同文档（join 房间、查冲突历史）。 */
    public boolean canRead(UUID userId, String tenantId, String docId) {
        return check(userId, tenantId, docId, AclPolicyEntity.Action.READ);
    }

    /** 是否有权修改该协同文档（提交增量、回滚版本）。 */
    public boolean canWrite(UUID userId, String tenantId, String docId) {
        return check(userId, tenantId, docId, AclPolicyEntity.Action.UPDATE);
    }

    private boolean check(UUID userId, String tenantId, String docId, AclPolicyEntity.Action action) {
        UUID pageId = parsePageId(docId);
        if (pageId == null) {
            log.warn("[collab] 拒绝 {}：docId 不是合法的页面 id → {}", action, docId);
            return false;
        }
        try {
            wikiPageService.get(pageId, tenantId);
        } catch (ResponseStatusException notFound) {
            log.warn("[collab] 拒绝 {}：页面 {} 不属于租户 {}（user={}）",
                    action, pageId, tenantId, userId);
            return false;
        }
        try {
            aclEnforcer.assertCan(userId, tenantId, COLLECTION, action);
            return true;
        } catch (ResponseStatusException denied) {
            log.warn("[collab] 拒绝 {}：ACL 未授予 user={} 对 {}/{} 的权限",
                    action, userId, COLLECTION, pageId);
            return false;
        }
    }

    private static UUID parsePageId(String docId) {
        if (docId == null || docId.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(docId.trim());
        } catch (IllegalArgumentException notAId) {
            return null;
        }
    }
}
