package com.nocobase.workflow.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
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
                "http://172.16.0.9/internal",
                "http://100.64.0.1/cgnat",
                "http://192.0.2.10/documentation",
                "http://198.18.0.1/benchmark",
                "http://198.51.100.7/documentation",
                "http://203.0.113.9/documentation",
                "http://224.0.0.1/multicast",
                "http://255.255.255.255/broadcast"}) {
            assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(url, ""))
                    .as(url)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void blocksIpv4LiteralWithoutDnsResolution() {
        // IP 字面量不会经过 DnsResolver；安全客户端仍需在发送前拦截。
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(
                "http://127.0.0.1:8080/internal", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blocksIpv6SpecialRanges() throws Exception {
        for (InetAddress address : new InetAddress[] {
                ipv6("fc00::1"),
                ipv6("fd12:3456::1"),
                ipv6("2001:db8::1"),
                ipv6("100::1"),
                ipv6("2001::1"),
                ipv6("2002:7f00:0001::1"),
                nat64("10.0.0.1")}) {
            assertThat(OutboundUrlGuard.isInternal(address))
                    .as(address.getHostAddress())
                    .isTrue();
        }
    }

    @Test
    void allowsPublicAddresses() throws Exception {
        assertThat(OutboundUrlGuard.isInternal(InetAddress.getByName("8.8.8.8"))).isFalse();
        assertThat(OutboundUrlGuard.isInternal(InetAddress.getByName("1.1.1.1"))).isFalse();
        assertThat(OutboundUrlGuard.isInternal(ipv6("2001:4860:4860::8888"))).isFalse();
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
    void unresolvableHostFailsClosed() {
        assertThatThrownBy(() -> OutboundUrlGuard.ensureAllowed(
                "http://does-not-exist-" + System.nanoTime() + ".invalid/hook", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unresolvable");
    }

    @Test
    void resolveAndValidateRejectsPrivateAddress() {
        assertThatThrownBy(() -> OutboundUrlGuard.resolveAndValidate("127.0.0.1", ""))
                .isInstanceOf(UnknownHostException.class)
                .hasMessageContaining("internal address");
        assertThatThrownBy(() -> OutboundUrlGuard.resolveAndValidate("localhost", ""))
                .isInstanceOf(UnknownHostException.class);
    }

    @Test
    void resolveAndValidateHonoursExemption() throws Exception {
        assertThat(OutboundUrlGuard.resolveAndValidate("127.0.0.1", "127.0.0.1"))
                .isNotEmpty();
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

    private static InetAddress ipv6(String literal) throws UnknownHostException {
        return InetAddress.getByName(literal);
    }

    /** 64:ff9b::/96 NAT64 地址，内嵌给定 IPv4。 */
    private static InetAddress nat64(String ipv4) throws UnknownHostException {
        InetAddress v4 = InetAddress.getByName(ipv4);
        byte[] b = new byte[16];
        b[0] = 0x00;
        b[1] = 0x64;
        b[2] = (byte) 0xff;
        b[3] = (byte) 0x9b;
        System.arraycopy(v4.getAddress(), 0, b, 12, 4);
        return InetAddress.getByAddress(b);
    }
}
