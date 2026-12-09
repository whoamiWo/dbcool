package com.nocobase.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.nocobase.workflow.handler.OutboundHttpClients;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 企业微信自定义机器人 webhook 通知器。
 * config: {
 *   "webhook_url": "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=..."
 * }
 * payload.data.markdown.title / markdown.text 会被渲染为 markdown 消息。
 */
@Component
public class WeComDispatcher implements NotificationDispatcher {
    private static final Logger log = LoggerFactory.getLogger(WeComDispatcher.class);
    private RestTemplate http = OutboundHttpClients.restTemplate("");
    private final ObjectMapper mapper = new ObjectMapper();

    @org.springframework.beans.factory.annotation.Autowired
    void configureOutboundHttp(
            @org.springframework.beans.factory.annotation.Value("${app.outbound.allow-private-hosts:}")
            String allowPrivateHosts) {
        this.http = OutboundHttpClients.restTemplate(allowPrivateHosts);
    }

    @Override
    public NotificationChannelEntity.Type supportedType() {
        return NotificationChannelEntity.Type.WE_COM;
    }

    @Override
    public SendResult send(NotificationChannelEntity channel, String recipient, Map<String, Object> payload) {
        Map<String, Object> cfg = channel.getConfig();
        String url = (String) cfg.get("webhook_url");
        if (url == null || url.isBlank()) {
            return SendResult.error("wecom webhook_url missing");
        }

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            Object data = payload.get("data");
            if (data instanceof Map) {
                Map<?, ?> dataMap = (Map<?, ?>) data;
                if ("markdown".equalsIgnoreCase((String) dataMap.get("type"))) {
                    body.put("msgtype", "markdown");
                    Map<String, String> md = new LinkedHashMap<>();
                    md.put("content", (String) dataMap.get("text"));
                    body.put("markdown", md);
                } else {
                    body.put("msgtype", "text");
                    body.put("text", dataMap);
                }
            } else {
                body.put("msgtype", "text");
                Map<String, String> txt = new LinkedHashMap<>();
                txt.put("content", recipient);
                body.put("text", txt);
            }

            String json = mapper.writeValueAsString(body);
            HttpHeaders headers = new HttpHeaders();
            headers.set("Content-Type", "application/json");
            ResponseEntity<String> resp = http.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(json, headers), String.class);
            if (resp.getStatusCode().value() == 200) {
                log.info("[WeCom] webhook sent: {}", resp.getBody());
                return SendResult.ok(resp.getBody());
            } else {
                log.warn("[WeCom] webhook failed: {} {}", resp.getStatusCode().value(), resp.getBody());
                return SendResult.error("http " + resp.getStatusCode().value());
            }
        } catch (HttpStatusCodeException e) {
            log.warn("[WeCom] webhook failed: {} {}", e.getStatusCode().value(),
                    e.getResponseBodyAsString());
            return SendResult.error("http " + e.getStatusCode().value());
        } catch (Exception e) {
            log.error("[WeCom] webhook error", e);
            return SendResult.error(e.getMessage());
        }
    }
}