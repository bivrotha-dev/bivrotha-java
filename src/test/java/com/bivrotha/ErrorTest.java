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
    void retryableAndRetryAfterComeFromTheBody() {
        BivrothaException limited = new BivrothaException(429,
                "{\"error\":\"rate_limited\",\"retryable\":true,\"retryAfter\":12}");
        assertTrue(limited.retryable());
        assertEquals(12, limited.retryAfter());
        assertFalse(new BivrothaException(503,
                "{\"error\":\"profile_unavailable\",\"retryable\":false}").retryable());
        assertTrue(new BivrothaException(400, "{\"error\":\"x\",\"retryable\":true}").retryable());
        BivrothaException old = new BivrothaException(502, "{\"error\":\"upstream_error\"}");
        assertTrue(old.retryable());
        assertEquals(0, old.retryAfter());
    }

    @Test
    void eraseRateLimitedIsNotRetryableAndCarriesRetryAfter() {
        BivrothaException e = BivrothaException.of(429, "{\"error\":\"erase_rate_limited\"}", 1800);
        assertEquals("erase_rate_limited", e.code());
        assertEquals(1800, e.retryAfter());
        assertFalse(e.retryable());
        assertTrue(BivrothaException.of(429, "{}", 5).retryable());
        assertEquals(5, BivrothaException.of(503, "{}", 5).retryAfter());
    }

    @Test
    void quotaExceededIsNotRetriedAndExposesTheQuota() {
        BivrothaException e = BivrothaException.of(429, "{\"error\":\"quota_exceeded\",\"meter\":\"accepted_events\","
                + "\"scope\":\"plan\",\"limit\":100000,\"used\":100000,\"resetsAt\":\"2027-01-01T00:00:00Z\","
                + "\"upgradeUrl\":\"https://app.bivrotha.com/billing?orgId=o1\",\"retryable\":false,\"retryAfter\":1080000}", 1080000);
        assertTrue(e instanceof QuotaExceededException);
        QuotaExceededException q = (QuotaExceededException) e;
        assertEquals("accepted_events", q.meter());
        assertEquals("plan", q.scope());
        assertEquals(100000L, q.limit());
        assertEquals(100000L, q.used());
        assertEquals("2027-01-01T00:00:00Z", q.resetsAt());
        assertEquals("https://app.bivrotha.com/billing?orgId=o1", q.upgradeUrl());
        assertEquals(1080000, q.retryAfter());
        assertFalse(q.retryable());
        // an older server's body does not say retryable:false
        assertFalse(BivrothaException.of(429, "{\"error\":\"quota_exceeded\"}").retryable());
        // rate_limited stays retried
        BivrothaException r = BivrothaException.of(429, "{\"error\":\"rate_limited\"}");
        assertFalse(r instanceof QuotaExceededException);
        assertTrue(r.retryable());
    }
}
