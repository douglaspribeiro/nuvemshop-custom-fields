package br.com.nuvemcustomfields.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AdminCsrfInterceptorTest {

    private final AdminCsrfInterceptor interceptor = new AdminCsrfInterceptor();

    private MockHttpServletRequest request(String method) {
        var request = new MockHttpServletRequest(method, "/admin/billing/cancel");
        request.setScheme("https");
        request.setServerName("app.example.com");
        request.setServerPort(443);
        return request;
    }

    @Test
    void allowsReadMethods() throws Exception {
        assertThat(interceptor.preHandle(request("GET"), new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    void allowsSameOriginPost() throws Exception {
        var request = request("POST");
        request.addHeader("Origin", "https://app.example.com");
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    void blocksCrossSiteFormPost() throws Exception {
        var request = request("POST");
        request.addHeader("Origin", "https://evil.example");
        var response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void blocksCrossSiteRefererWhenOriginAbsent() throws Exception {
        var request = request("POST");
        request.addHeader("Referer", "https://evil.example/page");
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isFalse();
    }

    @Test
    void allowsPostWithoutOriginOrReferer() throws Exception {
        assertThat(interceptor.preHandle(request("POST"), new MockHttpServletResponse(), new Object())).isTrue();
    }
}
