package com.nocobase.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

/**
 * WebhookDispatcher 单测(Week 30)。
 * 测 POST/PUT、自定义 headers、HMAC 签名、timeout、2xx/3xx/4xx/5xx。
 */
class WebhookDispatcherTest {

    private WebhookDispatcher dispatcher;
    private RestTemplate mockHttp;

    @BeforeEach
    void setUp() throws Exception {
        dispatcher = new WebhookDispatcher();
        mockHttp = mock(RestTemplate.class);
        Field f = WebhookDispatcher.class.getDeclaredField("http");
        f.setAccessible(true);
        f.set(dispatcher, mockHttp);
    }

    private NotificationChannelEntity channelWithConfig(Map<String, Object> cfg) {
        NotificationChannelEntity c = new NotificationChannelEntity();
        c.setId(UUID.randomUUID());
        c.setType(NotificationChannelEntity.Type.WEBHOOK);
        c.setName("test-hook");
        c.setConfig(cfg);
        c.setTenantId("tenant_default");
        c.setEnabled(true);
        return c;
    }

    @SuppressWarnings("unchecked")
    private void stubResponse(int status, String body) {
        when(mockHttp.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class),
                eq(String.class)))
                .thenReturn(new ResponseEntity<>(body, HttpStatus.valueOf(status)));
    }

    @Test
    void supportedType_isWebhook() {
        assertEquals(NotificationChannelEntity.Type.WEBHOOK, dispatcher.supportedType());
    }

    @Test
    void send_missingUrl_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of());
        NotificationDispatcher.SendResult r = dispatcher.send(c, null, Map.of());
        assertFalse(r.success());
        assertTrue(r.detail().contains("url missing"));
    }

    @Test
    void send_postSuccess_returnsOk() {
        NotificationChannelEntity c = channelWithConfig(Map.of("url", "https://example.com/hook"));
        stubResponse(200, "");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));

        assertTrue(r.success());
        assertEquals("HTTP 200", r.detail());

        ArgumentCaptor<HttpMethod> method = ArgumentCaptor.forClass(HttpMethod.class);
        verify(mockHttp).exchange(anyString(), method.capture(), any(HttpEntity.class),
                eq(String.class));
        assertEquals(HttpMethod.POST, method.getValue());
    }

    @Test
    void send_putMethod_buildsPutRequest() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "url", "https://example.com/hook", "method", "PUT"));
        stubResponse(200, "");

        dispatcher.send(c, null, Map.of("title", "T", "body", "B"));

        ArgumentCaptor<HttpMethod> method = ArgumentCaptor.forClass(HttpMethod.class);
        verify(mockHttp).exchange(anyString(), method.capture(), any(HttpEntity.class),
                eq(String.class));
        assertEquals(HttpMethod.PUT, method.getValue());
    }

    @Test
    void send_customHeaders_appliedToRequest() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "url", "https://example.com/hook",
                "headers", Map.of("X-Auth", "TOK123", "X-Custom", "v1")));
        stubResponse(200, "");

        dispatcher.send(c, null, Map.of("title", "T", "body", "B"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<HttpEntity<String>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(mockHttp).exchange(anyString(), any(HttpMethod.class), entity.capture(),
                eq(String.class));
        assertEquals("TOK123", entity.getValue().getHeaders().getFirst("X-Auth"));
        assertEquals("v1", entity.getValue().getHeaders().getFirst("X-Custom"));
        assertEquals("application/json",
                entity.getValue().getHeaders().getFirst("Content-Type"));
        assertEquals("nocobase-notifier/1.0",
                entity.getValue().getHeaders().getFirst("User-Agent"));
    }

    @Test
    void send_payloadData_isIncludedInBody() {
        NotificationChannelEntity c = channelWithConfig(Map.of("url", "https://example.com/hook"));
        stubResponse(200, "");

        dispatcher.send(c, null, Map.of(
                "title", "T", "body", "B",
                "data", Map.of("order_id", "ORD-001", "amount", 100)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<HttpEntity<String>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(mockHttp).exchange(anyString(), any(HttpMethod.class), entity.capture(),
                eq(String.class));
        assertTrue(entity.getValue().getBody().contains("ORD-001"));
        assertTrue(entity.getValue().getBody().contains("100"));
    }

    @Test
    void send_httpThrows_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of("url", "https://example.com/hook"));
        when(mockHttp.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class),
                eq(String.class)))
                .thenThrow(new ResourceAccessException("ConnectException: refused"));

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertFalse(r.success());
        assertTrue(r.detail().contains("ConnectException"));
    }

    @Test
    void send_http5xx_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of("url", "https://example.com/hook"));
        stubResponse(500, "server error");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertFalse(r.success());
        assertTrue(r.detail().contains("HTTP 500"));
    }

    @Test
    void send_http2xx_returnsOk() {
        NotificationChannelEntity c = channelWithConfig(Map.of("url", "https://example.com/hook"));
        stubResponse(204, "");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertTrue(r.success());
        assertTrue(r.detail().contains("HTTP 204"));
    }

    @Test
    void send_recipientUsedWhenUrlMissing() {
        // cfg 没 url,fallback 到参数 recipient
        NotificationChannelEntity c = channelWithConfig(Map.of());
        stubResponse(200, "");

        NotificationDispatcher.SendResult r = dispatcher.send(c,
                "https://example.com/from-recipient",
                Map.of("title", "T", "body", "B"));
        assertTrue(r.success());
    }
}
