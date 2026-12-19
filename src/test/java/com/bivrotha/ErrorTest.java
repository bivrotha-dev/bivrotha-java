package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ErrorTest {
    @Test
    void parsesApiErrorShape() {
        BivrothaException e = new BivrothaException(400, "{\"error\":\"invalid_request\","
                + "\"message\":\"bad\",\"fields\":[{\"path\":\"x\",\"rule\":\"r\"}],"
                + "\"requestId\":\"rq\",\"docs\":\"https://d\"}");
        assertEquals("invalid_request", e.code());
        assertEquals("rq", e.requestId());
        assertEquals("https://d", e.docs());
        assertEquals("x", e.fields().get(0).get("path"));
        assertTrue(e.getMessage().contains("bad"));
        assertFalse(e.retryable());
    }

    @Test
    void nonJsonBody() {
        BivrothaException e = new BivrothaException(503, "down");
        assertEquals("http_503", e.code());
        assertTrue(e.retryable());
    }

    @Test
    void eraseRateLimitedIsNotRetryableAndCarriesRetryAfter() {
        BivrothaException e = BivrothaException.of(429, "{\"error\":\"erase_rate_limited\"}", 1800);
        assertEquals("erase_rate_limited", e.code());
        assertEquals(1800, e.retryAfter().intValue());
        assertFalse(e.retryable());
        assertTrue(BivrothaException.of(429, "{}", 5).retryable());
    }
}
