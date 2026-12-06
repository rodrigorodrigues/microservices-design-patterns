package com.microservice.web.common.util;

import java.nio.charset.StandardCharsets;

import io.micrometer.tracing.BaggageInScope;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestIdFilterTest {
    private Tracer tracer;
    private RequestIdFilter filter;

    @BeforeEach
    void setup() {
        tracer = mock(Tracer.class);
        when(tracer.currentSpan()).thenReturn(mock(Span.class));
        when(tracer.createBaggageInScope(anyString(), anyString())).thenReturn(mock(BaggageInScope.class));
        filter = new RequestIdFilter(tracer);
    }

    private String run(MockHttpServletRequest request, MockFilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response.getHeader("requestId");
    }

    @Test
    void takesTheRequestIdHeaderFirst() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/people");
        request.addHeader("requestId", "from-header");
        request.addHeader("x-request-id", "from-istio");

        assertThat(run(request, new MockFilterChain())).isEqualTo("from-header");
        verify(tracer).createBaggageInScope("requestId", "from-header");
    }

    @Test
    void fallsBackToIstiosRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/people");
        request.addHeader("x-request-id", "a1b2c3d4-istio");

        assertThat(run(request, new MockFilterChain())).isEqualTo("a1b2c3d4-istio");
    }

    @Test
    void readsItFromTheJsonBodyAndKeepsTheBodyReadable() throws Exception {
        String body = "{\"fullName\":\"Ada\",\"requestId\":\"from-body-42\"}";
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/people");
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        MockFilterChain chain = new MockFilterChain();

        assertThat(run(request, chain)).isEqualTo("from-body-42");
        // the controller still gets the whole body
        HttpServletRequest seen = (HttpServletRequest) chain.getRequest();
        assertThat(new String(seen.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(body);
    }

    @Test
    void generatesOneOtherwiseAndIgnoresValuesThatAreNotIds() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/people");
        request.addHeader("requestId", "evil\nINFO forged log line");

        String requestId = run(request, new MockFilterChain());

        assertThat(requestId).matches("[0-9a-f-]{36}");
        verify(tracer).createBaggageInScope(eq("requestId"), eq(requestId));
    }
}
