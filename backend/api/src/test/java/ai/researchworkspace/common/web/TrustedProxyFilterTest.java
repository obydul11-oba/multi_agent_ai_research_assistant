package ai.researchworkspace.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TrustedProxyFilterTest {
    private static final String SECRET = "a-long-shared-secret-from-the-secret-manager";

    private static String remoteAddrAfter(TrustedProxyFilter filter, String secret, String clientIp) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr("10.0.0.5");
        if (secret != null) {
            request.addHeader(TrustedProxyFilter.SECRET_HEADER, secret);
        }
        if (clientIp != null) {
            request.addHeader(TrustedProxyFilter.CLIENT_IP_HEADER, clientIp);
        }
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        ServletRequest seen = chain.getRequest();
        return seen.getRemoteAddr();
    }

    @Test
    void theForwardedAddressIsUsedOnlyWithTheRightSecret() throws Exception {
        TrustedProxyFilter filter = new TrustedProxyFilter(SECRET);
        assertThat(remoteAddrAfter(filter, SECRET, "203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(remoteAddrAfter(filter, SECRET, " 2001:db8::1 ")).isEqualTo("2001:db8::1");
        assertThat(remoteAddrAfter(filter, "wrong", "203.0.113.7")).isEqualTo("10.0.0.5");
        assertThat(remoteAddrAfter(filter, null, "203.0.113.7")).isEqualTo("10.0.0.5");
    }

    @Test
    void withoutAConfiguredSecretTheHeadersAreIgnored() throws Exception {
        TrustedProxyFilter filter = new TrustedProxyFilter("");
        assertThat(remoteAddrAfter(filter, "", "203.0.113.7")).isEqualTo("10.0.0.5");
        assertThat(remoteAddrAfter(filter, SECRET, "203.0.113.7")).isEqualTo("10.0.0.5");
    }

    @Test
    void onlyAddressLiteralsAreAccepted() throws Exception {
        TrustedProxyFilter filter = new TrustedProxyFilter(SECRET);
        assertThat(remoteAddrAfter(filter, SECRET, "evil.example.org")).isEqualTo("10.0.0.5");
        assertThat(remoteAddrAfter(filter, SECRET, "203.0.113.7, 10.0.0.1")).isEqualTo("10.0.0.5");
        assertThat(remoteAddrAfter(filter, SECRET, "deadbeef")).isEqualTo("10.0.0.5");
        assertThat(remoteAddrAfter(filter, SECRET, null)).isEqualTo("10.0.0.5");
    }
}
