package br.com.nuvemcustomfields.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ActuatorProtectionInterceptorTest {

    private MockHttpServletRequest request(String remoteAddr) {
        var request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    @Test
    void withoutTokenOnlyLoopbackPasses() throws Exception {
        var interceptor = new ActuatorProtectionInterceptor("");
        assertThat(interceptor.preHandle(request("127.0.0.1"), new MockHttpServletResponse(), new Object())).isTrue();
        var response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("203.0.113.10"), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void withTokenRequiresMatchingHeader() throws Exception {
        var interceptor = new ActuatorProtectionInterceptor("secret-token");
        var ok = request("203.0.113.10");
        ok.addHeader("X-Actuator-Token", "secret-token");
        assertThat(interceptor.preHandle(ok, new MockHttpServletResponse(), new Object())).isTrue();

        var wrong = request("203.0.113.10");
        wrong.addHeader("X-Actuator-Token", "nope");
        assertThat(interceptor.preHandle(wrong, new MockHttpServletResponse(), new Object())).isFalse();
    }
}
