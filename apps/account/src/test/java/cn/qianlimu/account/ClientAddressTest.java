package cn.qianlimu.account;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClientAddressTest {
    private ClientAddress proxy(String ip) {
        var settings = mock(AccountSettings.class);
        when(settings.secure()).thenReturn(true);
        return new ClientAddress(settings, ip);
    }

    private MockHttpServletRequest connection(String peer) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", "198.51.100.100, 198.51.100.101");
        request.addHeader("Forwarded", "for=198.51.100.102");
        return request;
    }

    @Test void defaultAndUnknownPeersIgnoreForwardedValues() {
        var direct = connection("192.0.2.4");
        direct.addHeader("X-Real-IP", "198.51.100.99");
        assertThat(proxy("").resolve(direct)).isEqualTo("192.0.2.4");
        assertThat(proxy("192.0.2.5").resolve(direct)).isEqualTo("192.0.2.4");
        assertThat(proxy("192.0.2.4").resolve(connection("192.0.2.4"))).isEqualTo("192.0.2.4");
    }

    @Test void exactProxyNormalizesIpLiteralsAndRejectsAmbiguousValues() {
        var service = proxy("2001:db8::1");
        var request = connection("2001:0db8:0:0:0:0:0:1");
        request.addHeader("X-Real-IP", "2001:db8::abcd");
        assertThat(service.resolve(request)).isEqualTo("2001:db8:0:0:0:0:0:abcd");
        request.addHeader("X-Real-IP", "198.51.100.99");
        assertThatThrownBy(() -> service.resolve(request)).isInstanceOf(Problem.class);
        var v4 = connection("192.0.2.1");
        v4.addHeader("X-Real-IP", "203.0.113.45");
        assertThat(proxy("192.0.2.1").resolve(v4)).isEqualTo("203.0.113.45");
        assertThat(ClientAddress.literal("::ffff:192.0.2.1")).isEqualTo("192.0.2.1");
    }

    @Test void proxyCanOnlyBeOneAddressOnASecureOrigin() {
        var service = proxy("192.0.2.1");
        assertThatThrownBy(() -> new ClientAddress(mock(AccountSettings.class), "192.0.2.1"))
                .isInstanceOf(IllegalArgumentException.class);
        for (String bad : List.of("localhost","127.1","1.2.3.4:80","[::1]","::2%1","1.2.3.256","01.2.3.4",
                "127.0.0.1/32","192.0.2.1,192.0.2.2","0x7f000001","::ffff:010.0.0.1","192.0.2.1 ","123::abc::1")) {
            assertThatThrownBy(() -> proxy(bad)).isInstanceOf(IllegalArgumentException.class);
            var req = connection("192.0.2.1");
            req.addHeader("X-Real-IP", bad);
            assertThatThrownBy(() -> service.resolve(req)).isInstanceOf(Problem.class);
        }
    }
}
