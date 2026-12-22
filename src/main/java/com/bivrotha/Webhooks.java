package com.bivrotha;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The signature of a Bivrotha webhook delivery or signed envelope: {@code t=<unix>,v1=<hex hmac-sha256 of "<t>.<body>">}. */
public final class Webhooks {
    private Webhooks() {}

    /** The signature header name. */
    public static final String SIGNATURE_HEADER = "X-Bivrotha-Signature";
    /** The largest clock difference {@link #verifyWebhook} accepts when none is given, in seconds. */
    public static final long DEFAULT_TOLERANCE_SECONDS = 300;

    private static String mac(String secret, String msg) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] d = m.doFinal(msg.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The signature header value for {@code body} at unix time {@code unixSeconds}. */
    public static String signWebhook(String secret, String body, long unixSeconds) {
        return "t=" + unixSeconds + ",v1=" + mac(secret, unixSeconds + "." + body);
    }

    /**
     * Whether {@code header} signs {@code body} and its timestamp is within {@code toleranceSeconds}
     * (0 or less = 300) of {@code nowSeconds}. Any v1 may match: while a secret is rotated the header
     * carries one v1 per secret. Verify against the raw body, before any JSON parsing.
     */
    public static boolean verifyWebhook(String secret, String body, String header, long toleranceSeconds, long nowSeconds) {
        if (header == null) return false;
        long tol = toleranceSeconds <= 0 ? DEFAULT_TOLERANCE_SECONDS : toleranceSeconds;
        String ts = null;
        java.util.List<String> v1s = new java.util.ArrayList<>();
        for (String p : header.split(",")) {
            String part = p.trim();
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            String k = part.substring(0, eq), v = part.substring(eq + 1);
            if (k.equals("t")) ts = v;
            else if (k.equals("v1") && !v.isEmpty()) v1s.add(v);
        }
        long t;
        try {
            t = Long.parseLong(ts);
        } catch (NumberFormatException e) {
            return false;
        }
        if (v1s.isEmpty() || Math.abs(nowSeconds - t) > tol) return false;
        byte[] want = mac(secret, ts + "." + body).getBytes(StandardCharsets.UTF_8);
        boolean ok = false;
        for (String v : v1s) ok |= MessageDigest.isEqual(v.getBytes(StandardCharsets.UTF_8), want);
        return ok;
    }

    /** A verified webhook: its type, the family that sends it ({@code null} for a type this SDK version does not know), the delivery id and the parsed body. */
    public static final class WebhookEvent {
        public final String type;
        public final String family;
        public final String deliveryId;
        public final Object data;

        WebhookEvent(String type, String family, String deliveryId, Object data) {
            this.type = type;
            this.family = family;
            this.deliveryId = deliveryId;
            this.data = data;
        }
    }

    private static BivrothaException refusal(int status, String code, String message) {
        return new BivrothaException(status, Json.write(java.util.Map.of("error", code, "message", message)));
    }

    private static String lookup(String[] table, String key) {
        for (int i = 0; i + 1 < table.length; i += 2) if (table[i].equals(key)) return table[i + 1];
        return null;
    }

    private static String header(java.util.Map<String, String> headers, String name) {
        if (headers != null)
            for (java.util.Map.Entry<String, String> e : headers.entrySet())
                if (e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) return e.getValue();
        return null;
    }

    /** The type of a body that carries no X-Bivrotha-Event (journey sends, or a bare signature). */
    private static String typeOf(Object data) {
        if (!(data instanceof java.util.Map)) return null;
        java.util.Map<?, ?> m = (java.util.Map<?, ?>) data;
        if (m.get("type") instanceof String) return (String) m.get("type");
        if ("bivrotha".equals(m.get("source")) && ("firing".equals(m.get("status")) || "resolved".equals(m.get("status"))))
            return "alert." + m.get("status");
        if ("journey.send".equals(m.get("name"))) {
            boolean failed = m.get("attributes") instanceof java.util.Map && ((java.util.Map<?, ?>) m.get("attributes")).containsKey("reason");
            return failed ? "journey.message_failed" : "journey.message_sent";
        }
        if (m.get("kind") instanceof String && m.containsKey("change_id")) return (String) m.get("kind");
        return null;
    }

    /**
     * Verifies a webhook against its raw {@code body} and returns the typed event. Pass the request
     * headers, or {@code signature} alone with {@code event} naming the type. Throws
     * {@link BivrothaException} with code {@code webhook_signature_invalid} (401: bad or missing
     * signature, or a timestamp outside the tolerance) or {@code webhook_payload_invalid} (400: the body
     * is not JSON). The legacy {@code sha256=<hmac of body>} of status subscriptions is accepted. A type
     * this SDK version does not know comes back with a {@code null} family, so a type added later never
     * breaks a receiver; with {@code strict} it throws {@code webhook_unknown_type} instead.
     */
    public static WebhookEvent constructEvent(String secret, String body, java.util.Map<String, String> headers, String signature,
            String event, String deliveryId, boolean strict, long toleranceSeconds, long nowSeconds) throws BivrothaException {
        String sig = signature != null ? signature : header(headers, SIGNATURE_HEADER);
        boolean ok = sig != null && sig.startsWith("sha256=")
                ? MessageDigest.isEqual(sig.substring(7).getBytes(StandardCharsets.UTF_8), mac(secret, body).getBytes(StandardCharsets.UTF_8))
                : verifyWebhook(secret, body, sig, toleranceSeconds, nowSeconds);
        if (!ok)
            throw refusal(401, "webhook_signature_invalid", "webhook signature does not match the body, or its timestamp is outside the tolerance");
        Object data;
        try {
            data = Json.parse(body);
        } catch (RuntimeException e) {
            throw refusal(400, "webhook_payload_invalid", "webhook body is not JSON");
        }
        String named = header(headers, "X-Bivrotha-Event");
        if (named == null) named = event != null ? event : typeOf(data);
        if (named == null) throw refusal(400, "webhook_unknown_type", "the webhook names no event type");
        String successor = lookup(WebhookTypes.SUCCESSORS, named);
        String kind = successor != null ? successor : named;
        String family = lookup(WebhookTypes.TYPES, kind);
        if (family == null && strict) throw refusal(400, "webhook_unknown_type", "unknown webhook event type " + kind);
        String delivery = header(headers, "X-Bivrotha-Delivery");
        if (delivery == null) delivery = deliveryId;
        if (delivery == null && "management".equals(family) && data instanceof java.util.Map && ((java.util.Map<?, ?>) data).get("id") instanceof String)
            delivery = (String) ((java.util.Map<?, ?>) data).get("id");
        return new WebhookEvent(kind, family, delivery, data);
    }
}
