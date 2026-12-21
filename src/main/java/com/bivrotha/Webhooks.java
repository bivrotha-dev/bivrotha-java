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
}
