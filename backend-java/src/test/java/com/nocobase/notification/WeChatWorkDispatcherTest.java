package com.nocobase.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

/**
 * WeChatWorkDispatcher 单测(Week 30).
 */
class WeChatWorkDispatcherTest {

    private WeChatWorkDispatcher dispatcher;
    private RestTemplate mockHttp;

    @BeforeEach
    void setUp() throws Exception {
        dispatcher = new WeChatWorkDispatcher();
        mockHttp = mock(RestTemplate.class);
        Field f = WeChatWorkDispatcher.class.getDeclaredField("http");
        f.setAccessible(true);
        f.set(dispatcher, mockHttp);
    }

    private NotificationChannelEntity channelWithConfig(Map<String, Object> cfg) {
        NotificationChannelEntity c = new NotificationChannelEntity();
        c.setId(UUID.randomUUID());
        c.setType(NotificationChannelEntity.Type.WECHAT_WORK);
        c.setName("test");
        c.setConfig(cfg);
        c.setTenantId("tenant_default");
        c.setEnabled(true);
        return c;
    }

    private void stubResponse(int status, String body) {
        when(mockHttp.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class),
                eq(String.class)))
                .thenReturn(new ResponseEntity<>(body, HttpStatus.valueOf(status)));
    }

    @Test
    void supportedType_isWeChatWork() {
        assertEquals(NotificationChannelEntity.Type.WECHAT_WORK, dispatcher.supportedType());
    }

    @Test
    void send_missingUrl_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of());
        NotificationDispatcher.SendResult r = dispatcher.send(c, null, Map.of());
        assertFalse(r.success());
        assertTrue(r.detail().contains("missing"));
    }

    @Test
    void send_usesRecipientWhenWebhookUrlMissing() {
        NotificationChannelEntity c = channelWithConfig(Map.of());
        stubResponse(200, "{\"errcode\":0}");

        NotificationDispatcher.SendResult r = dispatcher.send(c,
                "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=FALLBACK",
                Map.of("title", "T", "body", "B"));
        assertTrue(r.success());
    }

    @Test
    void send_httpSuccess_returnsOk() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=ABC"));
        stubResponse(200, "ok");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "Hi", "body", "world"));
        assertTrue(r.success());
        assertTrue(r.detail().contains("HTTP 200"));
    }

    @Test
    void send_httpNon200_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=ABC"));
        stubResponse(403, "denied");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertFalse(r.success());
        assertTrue(r.detail().contains("HTTP 403"));
    }

    @Test
    void send_httpThrows_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=ABC"));
        when(mockHttp.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class),
                eq(String.class)))
                .thenThrow(new ResourceAccessException("ConnectException: refused"));

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertFalse(r.success());
        assertTrue(r.detail().contains("ConnectException"));
    }

    @Test
    void send_truncatesLongErrorBody() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=ABC"));
        stubResponse(500, "y".repeat(300));

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertFalse(r.success());
        assertTrue(r.detail().contains("..."));
    }
}
