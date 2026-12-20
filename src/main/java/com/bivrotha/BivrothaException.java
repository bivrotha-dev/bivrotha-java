package com.bivrotha;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Thrown for non-retryable (or exhausted) HTTP failures. {@link #code()}, {@link #fields()},
 * {@link #requestId()} and {@link #docs()} come from the API error shape
 * {@code {error, message, fields:[{path, rule}], requestId, docs, retryable, retryAfter}}.
 */
public class BivrothaException extends IOException {
    private final int status;
    private final String body;
    private final String code;
    private final List<Map<String, Object>> fields;
    private final String requestId;
    private final String docs;
    private final Boolean bodyRetryable;
    private long retryAfter;

    public BivrothaException(int status, String body) {
        this(status, body == null ? "" : body, parseObject(body == null ? "" : body), null);
    }

    BivrothaException(int status, String body, Map<?, ?> j, String code) {
        super("bivrotha: http " + status + " " + (code != null ? code : codeOf(status, j)) + ": " + messageOf(status, body, j));
        this.status = status;
        this.body = body;
        this.code = code != null ? code : codeOf(status, j);
        this.requestId = str(j.get("requestId"));
        this.docs = str(j.get("docs"));
        this.bodyRetryable = j.get("retryable") instanceof Boolean ? (Boolean) j.get("retryable") : null;
        this.retryAfter = j.get("retryAfter") instanceof Number && ((Number) j.get("retryAfter")).doubleValue() > 0
                ? (long) Math.ceil(((Number) j.get("retryAfter")).doubleValue()) : 0;
        List<Map<String, Object>> fs = new ArrayList<>();
        if (j.get("fields") instanceof List) {
            for (Object f : (List<?>) j.get("fields")) {
                if (f instanceof Map && ((Map<?, ?>) f).get("path") instanceof String) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> typed = (Map<String, Object>) f;
                    fs.add(typed);
                }
            }
        }
        this.fields = Collections.unmodifiableList(fs);
    }

    /** The typed exception for an error response: 402 plan_upgrade_required, 400 invalid_cursor, 403. */
    public static BivrothaException of(int status, String body) {
        String b = body == null ? "" : body;
        Map<?, ?> j = parseObject(b);
        if (status == 402 && "plan_upgrade_required".equals(j.get("error"))) return new PlanUpgradeRequiredException(status, b, j);
        if (status == 429 && "quota_exceeded".equals(j.get("error"))) return new QuotaExceededException(status, b, j);
        if (status == 400 && j.get("fields") instanceof List) {
            for (Object f : (List<?>) j.get("fields")) {
                if (f instanceof Map && "invalid_cursor".equals(((Map<?, ?>) f).get("rule"))) return new InvalidCursorException(status, b, j);
            }
        }
        if (status == 403) return new ForbiddenException(status, b, j);
        return new BivrothaException(status, b, j, null);
    }

    /** As {@link #of(int, String)}, with the Retry-After seconds of the response (null when absent); the header beats the body's. */
    public static BivrothaException of(int status, String body, Integer retryAfter) {
        BivrothaException e = of(status, body);
        if (retryAfter != null && retryAfter > 0) e.retryAfter = retryAfter;
        return e;
    }

    static Map<?, ?> parseObject(String body) {
        try {
            Object v = Json.parse(body);
            return v instanceof Map ? (Map<?, ?>) v : Map.of();
        } catch (RuntimeException e) {
            return Map.of(); // not JSON: the body becomes the message
        }
    }

    static String str(Object v) {
        return v instanceof String && !((String) v).isEmpty() ? (String) v : null;
    }

    private static String codeOf(int status, Map<?, ?> j) {
        String c = str(j.get("error"));
        if (c == null) c = str(j.get("code"));
        return c == null ? "http_" + status : c;
    }

    private static String messageOf(int status, String body, Map<?, ?> j) {
        String m = str(j.get("message"));
        if (m == null && body != null && !body.isEmpty()) {
            m = body.length() > 500 ? body.substring(0, 500) : body;
        }
        return m == null ? codeOf(status, j) : m;
    }

    public int status() { return status; }

    public String body() { return body; }

    /** The API's error code, e.g. {@code invalid_request}; {@code http_<status>} when absent. */
    public String code() { return code; }

    public List<Map<String, Object>> fields() { return fields; }

    public String requestId() { return requestId; }

    public String docs() { return docs; }

    /**
     * The body's {@code retryable} when the server sent it, else true for 408, 429 and 5xx. Never
     * {@code erase_rate_limited}: that 429 is the key's hourly cap on erasures, thrown at once with
     * {@link #retryAfter()} set.
     */
    public boolean retryable() {
        if ("erase_rate_limited".equals(code) || "quota_exceeded".equals(code)) return false;
        return bodyRetryable != null ? bodyRetryable : status == 408 || status == 429 || status >= 500;
    }

    /** Seconds to wait before trying again: the Retry-After header, else the body's {@code retryAfter}; 0 when neither. */
    public long retryAfter() { return retryAfter; }
}
