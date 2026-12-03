package com.nocobase.webhook;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.nocobase.config.AsyncTask;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestTemplate;

class WebhookTaskHandlerTest {

    private RestTemplate restTemplate;
    private WebhookTaskHandler handler;

    @BeforeEach
    void setUp() throws Exception {
        handler = new WebhookTaskHandler();
        restTemplate = mock(RestTemplate.class);
        Field f = WebhookTaskHandler.class.getDeclaredField("restTemplate");
        f.setAccessible(true);
        f.set(handler, restTemplate);
    }

    @Test
    void internalTarget_discardedWithoutAnyRequest() {
        AsyncTask task = task("http://169.254.169.254/latest/meta-data/");
        assertThatCode(() -> handler.handle(task)).doesNotThrowAnyException();
        verifyNoInteractions(restTemplate);
    }

    @Test
    void privateTarget_discardedWithoutAnyRequest() {
        assertThatCode(() -> handler.handle(task("http://10.0.0.7/internal/hook")))
                .doesNotThrowAnyException();
        verify(restTemplate, never()).exchange(anyString(), any(HttpMethod.class), any(), eq(String.class));
    }

    @Test
    void publicTarget_isPushed() {
        handler.handle(task("https://example.com/hook"));
        verify(restTemplate).exchange(eq("https://example.com/hook"), eq(HttpMethod.POST), any(), eq(String.class));
    }

    private AsyncTask task(String targetUrl) {
        return new AsyncTask(WebhookSubscriptionService.TASK_TYPE, UUID.randomUUID().toString(),
                "tenant_default",
                Map.of("targetUrl", targetUrl, "event", "record.created", "secret", "s3cret"),
                UUID.randomUUID(), "trace-1");
    }
}
