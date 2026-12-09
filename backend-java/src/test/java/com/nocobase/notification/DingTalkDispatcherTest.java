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
 * DingTalkDispatcher 单测(Week 30).
 */
class DingTalkDispatcherTest {

    private DingTalkDispatcher dispatcher;
    private RestTemplate mockHttp;

    @BeforeEach
    void setUp() throws Exception {
        dispatcher = new DingTalkDispatcher();
        mockHttp = mock(RestTemplate.class);
        Field f = DingTalkDispatcher.class.getDeclaredField("http");
        f.setAccessible(true);
        f.set(dispatcher, mockHttp);
    }

    private NotificationChannelEntity channelWithConfig(Map<String, Object> cfg) {
        NotificationChannelEntity c = new NotificationChannelEntity();
        c.setId(UUID.randomUUID());
        c.setType(NotificationChannelEntity.Type.DINGTALK);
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
    void supportedType_isDingTalk() {
        assertEquals(NotificationChannelEntity.Type.DINGTALK, dispatcher.supportedType());
    }

    @Test
    void send_missingWebhookUrl_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of());
        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));
        assertFalse(r.success());
        assertTrue(r.detail().contains("missing"));
    }

    @Test
    void send_withoutSecret_succeedsOnHttp200() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://oapi.dingtalk.com/robot/send?access_token=ABC"));
        stubResponse(200, "{\"errcode\":0}");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "Hi", "body", "world"));

        assertTrue(r.success());
        assertTrue(r.detail().contains("HTTP 200"));
    }

    @Test
    void send_withoutSecret_httpError_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://oapi.dingtalk.com/robot/send?access_token=ABC"));
        stubResponse(403, "forbidden");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "Hi", "body", "world"));

        assertFalse(r.success());
        assertTrue(r.detail().contains("HTTP 403"));
    }

    @Test
    void send_withSecret_appendsTimestampAndSign() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://oapi.dingtalk.com/robot/send",
                "secret", "SECxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"));
        stubResponse(200, "ok");

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "Hi", "body", "world"));

        assertTrue(r.success());
        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        verify(mockHttp).exchange(url.capture(), any(HttpMethod.class), any(HttpEntity.class),
                eq(String.class));
        assertTrue(url.getValue().contains("timestamp="), "URL 应包含 timestamp: " + url.getValue());
        assertTrue(url.getValue().contains("sign="), "URL 应包含 sign: " + url.getValue());
    }

    @Test
    void send_httpClientThrows_returnsError() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://oapi.dingtalk.com/robot/send?access_token=ABC"));
        when(mockHttp.exchange(anyString(), any(HttpMethod.class), any(HttpEntity.class),
                eq(String.class)))
                .thenThrow(new ResourceAccessException("ConnectException: refused"));

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));

        assertFalse(r.success());
        assertTrue(r.detail().contains("ConnectException"));
    }

    @Test
    void send_recipientUsedWhenWebhookUrlMissing() {
        // cfg 没 webhook_url,fallback 到参数 recipient
        NotificationChannelEntity c = channelWithConfig(Map.of());
        stubResponse(200, "ok");

        NotificationDispatcher.SendResult r = dispatcher.send(c,
                "https://oapi.dingtalk.com/robot/send?access_token=FALLBACK",
                Map.of("title", "T", "body", "B"));

        assertTrue(r.success());
    }

    @Test
    void send_truncatesLongResponseBody() {
        NotificationChannelEntity c = channelWithConfig(Map.of(
                "webhook_url", "https://oapi.dingtalk.com/robot/send?access_token=ABC"));
        stubResponse(500, "x".repeat(300));

        NotificationDispatcher.SendResult r = dispatcher.send(c, null,
                Map.of("title", "T", "body", "B"));

        assertFalse(r.success());
        // 500 路径用 truncate(.., 200),超过 200 应有省略号
        assertTrue(r.detail().contains("..."), "long body 应被截断: " + r.detail());
    }
}
