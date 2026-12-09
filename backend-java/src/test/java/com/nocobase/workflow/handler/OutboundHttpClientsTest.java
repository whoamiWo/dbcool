package com.nocobase.workflow.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

class OutboundHttpClientsTest {

    @Test
    void blocksPrivateIpLiteralBeforeConnecting() {
        RestTemplate client = OutboundHttpClients.restTemplate("");

        assertThatThrownBy(() -> client.getForEntity("http://127.0.0.1:1/internal", String.class))
                .hasMessageContaining("target host resolves to internal address");
    }

    @Test
    void doesNotFollowRedirects() throws Exception {
        AtomicInteger targetHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/start", exchange -> {
            exchange.getResponseHeaders().add("Location",
                    "http://127.0.0.1:" + port + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            targetHits.incrementAndGet();
            byte[] body = "reached".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            RestTemplate client = OutboundHttpClients.restTemplate("127.0.0.1");

            ResponseEntity<String> response = client.getForEntity(
                    "http://127.0.0.1:" + port + "/start", String.class);

            assertThat(response.getStatusCode().value()).isEqualTo(302);
            assertThat(targetHits.get()).isZero();
        } finally {
            server.stop(0);
        }
    }
}
