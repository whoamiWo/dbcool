package com.nocobase.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nocobase.auth.AclEnforcer;
import com.nocobase.auth.AclPolicyEntity;
import com.nocobase.wiki.WikiPageEntity;
import com.nocobase.wiki.WikiPageService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class CollabDocGuardTest {

    private WikiPageService wikiPageService;
    private AclEnforcer aclEnforcer;
    private CollabDocGuard guard;

    private final UUID userId = UUID.randomUUID();
    private final UUID pageId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        wikiPageService = mock(WikiPageService.class);
        aclEnforcer = mock(AclEnforcer.class);
        guard = new CollabDocGuard(wikiPageService, aclEnforcer);
    }

    @Test
    void nonUuidDocId_deniedWithoutTouchingStores() {
        assertThat(guard.canRead(userId, "t1", "not-a-uuid")).isFalse();
        assertThat(guard.canWrite(userId, "t1", "d1")).isFalse();
        verifyNoInteractions(wikiPageService, aclEnforcer);
    }

    @Test
    void pageInOtherTenant_deniedBeforeAcl() {
        when(wikiPageService.get(pageId, "tenant-b"))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "页面不存在"));

        assertThat(guard.canRead(userId, "tenant-b", pageId.toString())).isFalse();
        verify(aclEnforcer, never()).assertCan(any(), any(), any(), any());
    }

    @Test
    void aclDenied_returnsFalse() {
        when(wikiPageService.get(pageId, "t1")).thenReturn(new WikiPageEntity());
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "ACL 拒绝"))
                .when(aclEnforcer).assertCan(userId, "t1", "wiki_page", AclPolicyEntity.Action.UPDATE);

        assertThat(guard.canWrite(userId, "t1", pageId.toString())).isFalse();
    }

    @Test
    void pageInTenantAndAclGranted_returnsTrue() {
        when(wikiPageService.get(pageId, "t1")).thenReturn(new WikiPageEntity());

        assertThat(guard.canRead(userId, "t1", pageId.toString())).isTrue();
        verify(aclEnforcer).assertCan(userId, "t1", "wiki_page", AclPolicyEntity.Action.READ);
        assertThat(guard.canWrite(userId, "t1", pageId.toString())).isTrue();
        verify(aclEnforcer).assertCan(eq(userId), eq("t1"), eq("wiki_page"), eq(AclPolicyEntity.Action.UPDATE));
    }
}
