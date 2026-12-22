package com.bivrotha;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Identifier helpers (shared vectors: sdk/conformance.d/dx-sdk-helpers.json, run by every SDK). */
public final class Identifiers {
    private Identifiers() {}

    private static final Pattern EMAIL_IN_TEXT = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE_CHARS = Pattern.compile("^\\+?[0-9\\s().-]*$");
    private static final Pattern E164 = Pattern.compile("^[1-9][0-9]{7,14}$");
    private static final Pattern CODE = Pattern.compile("^[0-9]{1,3}$");
    // A key is secret by its whole segments (camelCase, _, -, .), never by a substring: max_tokens, token_count,
    // tokenizer and passwordless_enabled are not.
    private static final List<String> WORDS = java.util.Arrays.asList("password", "passwd", "pwd", "passphrase", "secret", "ssn", "cvv", "cvc", "authorization");
    private static final List<String> JOINED = java.util.Arrays.asList("apikey", "accesskey", "privatekey", "secretkey", "cardnumber", "cardnum", "accesstoken", "refreshtoken", "idtoken", "authtoken", "apitoken", "bearertoken", "sessiontoken", "csrftoken");
    private static final Pattern CAMEL = Pattern.compile("([a-z0-9])([A-Z])");
    private static final Pattern NON_ALNUM = Pattern.compile("[^A-Za-z0-9]+");

    /** Trimmed, lower-cased address; for gmail.com and googlemail.com also without dots and +tag. null when it is not an address. */
    public static String normalizeEmail(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int at = s.indexOf('@');
        if (at < 1 || at != s.lastIndexOf('@') || s.chars().anyMatch(Character::isWhitespace)) return null;
        String local = s.substring(0, at), domain = s.substring(at + 1);
        if (!domain.contains(".") || domain.startsWith(".") || domain.endsWith(".")) return null;
        if (domain.equals("gmail.com") || domain.equals("googlemail.com")) {
            int plus = local.indexOf('+');
            local = (plus < 0 ? local : local.substring(0, plus)).replace(".", "");
            domain = "gmail.com";
            if (local.isEmpty()) return null;
        }
        return local + "@" + domain;
    }

    /** E.164 (+14155552671) or null. A number without + or 00 needs defaultCallingCode (digits, e.g. "44"; may be null); its one leading 0 is dropped, except for code 1. */
    public static String normalizePhone(String raw, String defaultCallingCode) {
        String s = raw.trim();
        if (!PHONE_CHARS.matcher(s).matches()) return null;
        String digits = s.replaceAll("\\D", "");
        if (s.startsWith("+")) {
            // the digits are the full number
        } else if (digits.startsWith("00")) {
            digits = digits.substring(2);
        } else if (defaultCallingCode != null && CODE.matcher(defaultCallingCode).matches()) {
            digits = defaultCallingCode + (defaultCallingCode.equals("1") ? digits : digits.replaceFirst("^0", ""));
        } else {
            return null;
        }
        return E164.matcher(digits).matches() ? "+" + digits : null;
    }

    /** SHA-256 (lower-case hex) of the normalized email or phone ("email" or "phone"), the form ad platforms match on; null when it does not normalize. */
    public static String hashIdentifier(String kind, String raw, String defaultCallingCode) {
        if (!kind.equals("email") && !kind.equals("phone")) throw new IllegalArgumentException("kind is email or phone");
        String v = kind.equals("email") ? normalizeEmail(raw) : normalizePhone(raw, defaultCallingCode);
        if (v == null) return null;
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8))) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean secretKey(String key) {
        List<String> seg = new ArrayList<>();
        for (String p : NON_ALNUM.split(CAMEL.matcher(key).replaceAll("$1 $2"))) if (!p.isEmpty()) seg.add(p.toLowerCase(Locale.ROOT));
        if (seg.size() == 1 && seg.get(0).equals("token")) return true;
        for (int i = 0; i < seg.size(); i++) {
            String w = seg.get(i);
            if (WORDS.contains(w) || JOINED.contains(w) || (i > 0 && JOINED.contains(seg.get(i - 1) + w))) return true;
        }
        return false;
    }

    /** scrubPii without allow or deny. */
    public static Object scrubPii(Object value) {
        return scrubPii(value, java.util.Collections.<String>emptyList(), java.util.Collections.<String>emptyList());
    }

    /**
     * A copy (maps, lists and strings) with secret keys set to "[redacted]" and email addresses in text to "[email]".
     * allow and deny are key names (any case, exact) that are never or always redacted; deny wins.
     */
    public static Object scrubPii(Object value, List<String> allow, List<String> deny) {
        if (value instanceof String) return EMAIL_IN_TEXT.matcher((String) value).replaceAll("[email]");
        if (value instanceof List<?>) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<?>) value) out.add(scrubPii(o, allow, deny));
            return out;
        }
        if (value instanceof Map<?, ?>) {
            Map<Object, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                String k = e.getKey().toString();
                boolean denied = containsIgnoreCase(deny, k);
                boolean hit = denied || (!containsIgnoreCase(allow, k) && secretKey(k));
                out.put(e.getKey(), hit ? "[redacted]" : scrubPii(e.getValue(), allow, deny));
            }
            return out;
        }
        return value;
    }

    private static boolean containsIgnoreCase(List<String> l, String k) {
        for (String x : l) if (x.equalsIgnoreCase(k)) return true;
        return false;
    }
}
