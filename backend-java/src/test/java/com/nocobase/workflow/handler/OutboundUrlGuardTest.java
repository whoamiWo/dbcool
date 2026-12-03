package com.nocobase.workflow.handler;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class OutboundUrlGuardTest {

    @Test
    void blocksCloudMetadataAddress() {
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(
                "http://169.254.169.254/latest/meta-data/", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("internal address");
    }

    @Test
    void blocksLoopbackAndPrivateRanges() {
        for (String url : new String[] {
                "http://127.0.0.1:8080/actuator/env",
                "http://localhost:9200/_cat/indices",
                "http://10.0.0.5/api",
                "http://192.168.1.1/router",
                "http://172.16.0.9/internal"}) {
            assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(url, ""))
                    .as(url)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void blocksNonHttpSchemes() {
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed("file:///etc/passwd", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scheme not allowed");
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed("gopher://127.0.0.1:6379/_INFO", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void exemptHostListAllowsExplicitHostOnly() {
        assertThatCode(() -> OutboundUrlGuard.ensureAllowed(
                "http://localhost:8080/hook", "localhost"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(
                "http://127.0.0.1:8080/hook", "localhost"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> OutboundUrlGuard.ensureAllowed(
                "http://10.1.2.3/internal", "10.1.2.3"))
                .doesNotThrowAnyException();
    }

    @Test
    void wildcardExemptionAllowsEverything() {
        assertThatCode(() -> OutboundUrlGuard.ensureAllowed(
                "http://169.254.169.254/latest/meta-data/", "*"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsBlankAndHostlessUrls() {
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(" ", ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed("http:///path", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no host");
    }
}
