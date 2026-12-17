package com.bivrotha;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Thrown for non-retryable (or exhausted) HTTP failures. {@link #code()}, {@link #fields()},
 * {@link #requestId()} and {@link #docs()} come from the API error shape
 * {@code {error, message, fields:[{path, rule}], requestId, docs}}.
 */
public final class BivrothaException extends IOException {
    private final int status;
    private final String body;
    private final String code;
    private final List<Map<String, Object>> fields;
    private final String requestId;
    private final String docs;

    public BivrothaException(int status, String body) {
        this(status, body == null ? "" : body, parseObject(body == null ? "" : body));
    }

    private BivrothaException(int status, String body, Map<?, ?> j) {
        super("bivrotha: http " + status + " " + codeOf(status, j) + ": " + messageOf(status, body, j));
        this.status = status;
        this.body = body;
        this.code = codeOf(status, j);
        this.requestId = str(j.get("requestId"));
        this.docs = str(j.get("docs"));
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

    private static Map<?, ?> parseObject(String body) {
        try {
            Object v = Json.parse(body);
            return v instanceof Map ? (Map<?, ?>) v : Map.of();
        } catch (RuntimeException e) {
            return Map.of(); // not JSON: the body becomes the message
        }
    }

    private static String str(Object v) {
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

    /** True for 408, 429 and 5xx. */
    public boolean retryable() { return status == 408 || status == 429 || status >= 500; }
}
