package com.microservice.web.common.util;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.micrometer.tracing.BaggageInScope;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts a requestId into the tracing baggage of every request, so it is in every log line
 * ({@code [service,traceId,spanId,requestId=...]}), a tag on the span ({@code management.tracing.baggage.tag-fields})
 * and sent on to downstream services as the {@code requestId} header ({@code management.tracing.baggage.remote-fields}).
 * <p>
 * Taken from, in order: the {@code requestId} header, Istio's {@code x-request-id} header, a {@code "requestId"} field
 * in a JSON body (up to 64 KB), else a new UUID. Values that don't look like an id are ignored (no log injection).
 * The value is returned in the response's {@code requestId} header.
 */
public class RequestIdFilter extends OncePerRequestFilter {
    public static final String REQUEST_ID = "requestId";

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Pattern BODY_FIELD = Pattern.compile("\"requestId\"\\s*:\\s*\"([^\"]{1,128})\"");
    private static final int MAX_BODY = 64 * 1024;

    private final Tracer tracer;

    public RequestIdFilter(Tracer tracer) {
        this.tracer = tracer;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        HttpServletRequest req = request;
        String requestId = valid(request.getHeader(REQUEST_ID));
        if (requestId == null) {
            requestId = valid(request.getHeader("x-request-id"));
        }
        if (requestId == null && isSmallJsonBody(request)) {
            CachedBodyRequest cached = new CachedBodyRequest(request);
            req = cached;
            Matcher m = BODY_FIELD.matcher(new String(cached.body, StandardCharsets.UTF_8));
            requestId = m.find() ? valid(m.group(1)) : null;
        }
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
        }
        response.setHeader(REQUEST_ID, requestId);
        if (logger.isDebugEnabled()) {
            logger.debug("requestId=" + requestId + ", in a trace: " + (tracer != null && tracer.currentSpan() != null));
        }

        if (tracer == null || tracer.currentSpan() == null) {
            chain.doFilter(req, response);
            return;
        }
        try (BaggageInScope ignored = tracer.createBaggageInScope(REQUEST_ID, requestId)) {
            chain.doFilter(req, response);
        }
    }

    private static String valid(String value) {
        return value != null && VALID.matcher(value).matches() ? value : null;
    }

    private static boolean isSmallJsonBody(HttpServletRequest request) {
        long length = request.getContentLengthLong();
        return length > 0 && length <= MAX_BODY && request.getContentType() != null
            && MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(request.getContentType()));
    }

    /** The request with its body read once and replayed, so the controller can still read it. */
    static class CachedBodyRequest extends HttpServletRequestWrapper {
        final byte[] body;

        CachedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            this.body = request.getInputStream().readAllBytes();
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
