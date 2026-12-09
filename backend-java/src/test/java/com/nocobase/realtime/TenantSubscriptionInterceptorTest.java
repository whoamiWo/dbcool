package com.nocobase.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.GenericMessage;

/** PHASE105: TenantSubscriptionInterceptor 测试。 */
class TenantSubscriptionInterceptorTest {

    private final CollabDocGuard docGuard = mock(CollabDocGuard.class);
    private final TenantSubscriptionInterceptor interceptor = new TenantSubscriptionInterceptor(docGuard);

    @Test
    void preSend_notSubscribe_returnsMessage() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        Message<?> msg = new GenericMessage<>("test", accessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(msg, mock(MessageChannel.class));

        assertThat(result).isSameAs(msg);
    }

    @Test
    void preSend_missingTenantInDest_returnsNull() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/doc1"); // 无租户段
        Message<?> msg = new GenericMessage<>("test", accessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(msg, mock(MessageChannel.class));

        assertThat(result).isNull();
    }

    @Test
    void preSend_unauthenticated_returnsNull() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/t-t1.collab.doc1");
        // 无 principal
        Message<?> msg = new GenericMessage<>("test", accessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(msg, mock(MessageChannel.class));

        assertThat(result).isNull();
    }

    @Test
    void preSend_tenantMismatch_returnsNull() {
        UUID userId = UUID.randomUUID();
        StompPrincipal principal = new StompPrincipal(userId, "u1", "t1");

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/t-t2.collab.doc1"); // t2
        accessor.setUser(principal); // 但用户属于 t1

        Message<?> msg = new GenericMessage<>("test", accessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(msg, mock(MessageChannel.class));

        assertThat(result).isNull();
    }

    @Test
    void preSend_tenantMatch_returnsMessage() {
        UUID userId = UUID.randomUUID();
        StompPrincipal principal = new StompPrincipal(userId, "u1", "t1");

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/t-t1.alerts");
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(StompPrincipal.KEY, principal);
        accessor.setSessionAttributes(attrs);

        Message<?> result = interceptor.preSend(
                new GenericMessage<>("test", accessor.getMessageHeaders()),
                mock(MessageChannel.class));

        assertThat(result).isNotNull();
    }

    @Test
    void preSend_tenantMatchNonCollab_doesNotRequireDocAcl() {
        UUID userId = UUID.randomUUID();
        UUID channelId = UUID.randomUUID();
        StompPrincipal principal = new StompPrincipal(userId, "u1", "t1");

        Message<?> result = interceptor.preSend(
                subscribe(StompDestinations.channelTopic("t1", channelId), principal),
                mock(MessageChannel.class));

        assertThat(result).isNotNull();
        verify(docGuard, never()).canRead(userId, "t1", channelId.toString());
    }

    @Test
    void preSend_collabReadAllowed_returnsMessage() {
        UUID userId = UUID.randomUUID();
        String docId = UUID.randomUUID().toString();
        StompPrincipal principal = new StompPrincipal(userId, "u1", "t1");
        when(docGuard.canRead(userId, "t1", docId)).thenReturn(true);

        Message<?> result = interceptor.preSend(
                subscribe(StompDestinations.collabTopic("t1", docId), principal),
                mock(MessageChannel.class));

        assertThat(result).isNotNull();
        verify(docGuard).canRead(userId, "t1", docId);
    }

    @Test
    void preSend_collabReadDenied_returnsNull() {
        UUID userId = UUID.randomUUID();
        String docId = UUID.randomUUID().toString();
        StompPrincipal principal = new StompPrincipal(userId, "u1", "t1");
        when(docGuard.canRead(userId, "t1", docId)).thenReturn(false);

        Message<?> result = interceptor.preSend(
                subscribe(StompDestinations.collabTopic("t1", docId), principal),
                mock(MessageChannel.class));

        assertThat(result).isNull();
    }

    @Test
    void preSend_collabWithMalformedDocId_returnsNullWithoutAcl() {
        UUID userId = UUID.randomUUID();
        StompPrincipal principal = new StompPrincipal(userId, "u1", "t1");

        Message<?> result = interceptor.preSend(
                subscribe(StompDestinations.tenantPrefix("t1") + "collab.doc.extra", principal),
                mock(MessageChannel.class));

        assertThat(result).isNull();
        verify(docGuard, never()).canRead(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    private static Message<?> subscribe(String destination, StompPrincipal principal) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination(destination);
        accessor.setUser(principal);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(StompPrincipal.KEY, principal);
        accessor.setSessionAttributes(attrs);
        return new GenericMessage<>("test", accessor.getMessageHeaders());
    }

}
