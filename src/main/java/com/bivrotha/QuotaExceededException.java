package com.bivrotha;

import java.util.Map;

/**
 * 429 quota_exceeded: the plan's monthly quota on {@link #meter()} is used up until
 * {@link #resetsAt()}. Never retried; {@link #retryAfter()} is the seconds to the reset.
 */
public class QuotaExceededException extends BivrothaException {
    private final String meter;
    private final String scope;
    private final Long limit;
    private final Long used;
    private final String resetsAt;
    private final String upgradeUrl;

    QuotaExceededException(int status, String body, Map<?, ?> j) {
        super(status, body, j, null);
        this.meter = str(j.get("meter"));
        this.scope = str(j.get("scope"));
        this.limit = j.get("limit") instanceof Number ? ((Number) j.get("limit")).longValue() : null;
        this.used = j.get("used") instanceof Number ? ((Number) j.get("used")).longValue() : null;
        this.resetsAt = str(j.get("resetsAt"));
        this.upgradeUrl = str(j.get("upgradeUrl"));
    }

    /** The metered quantity, e.g. accepted_events. */
    public String meter() { return meter; }

    /** {@code plan} or {@code dev_allowance}. */
    public String scope() { return scope; }

    public Long limit() { return limit; }

    public Long used() { return used; }

    /** RFC 3339 instant the meter starts again. */
    public String resetsAt() { return resetsAt; }

    public String upgradeUrl() { return upgradeUrl; }
}
