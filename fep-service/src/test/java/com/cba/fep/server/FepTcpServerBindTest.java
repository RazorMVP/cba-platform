package com.cba.fep.server;

import com.cba.fep.iso.IsoMessageFactory;
import com.cba.fep.router.MessageRouter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * {@code fep.tcp.bind-address}: the ISO 8583 listener takes card authorizations with no login, so a
 * local run must be able to keep it off the network. Default stays every interface (server behaviour
 * unchanged).
 */
@DisplayName("FepTcpServer — listener bind address")
class FepTcpServerBindTest {

    private static InetSocketAddress startAndGetAddress(String bindAddress) throws Exception {
        FepTcpServer server = new FepTcpServer(mock(IsoMessageFactory.class), mock(MessageRouter.class));
        ReflectionTestUtils.setField(server, "tcpPort", 0);
        ReflectionTestUtils.setField(server, "bindAddress", bindAddress);
        server.start();
        try {
            return (InetSocketAddress) server.localAddress();
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("127.0.0.1 binds to loopback only")
    void loopback() throws Exception {
        InetSocketAddress address = startAndGetAddress("127.0.0.1");

        assertThat(address.getAddress().isLoopbackAddress()).as(address.toString()).isTrue();
        assertThat(address.getPort()).isPositive();
    }

    @Test
    @DisplayName("default 0.0.0.0 binds every interface, as before")
    void everyInterface() throws Exception {
        InetSocketAddress address = startAndGetAddress("0.0.0.0");

        assertThat(address.getAddress().isAnyLocalAddress()).as(address.toString()).isTrue();
    }
}
