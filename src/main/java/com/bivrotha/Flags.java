package com.bivrotha;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Flags ruleset v2 evaluation, mirroring engine/crates/experiment and sdk/py/bivrotha/flags.py.
 * Pure: no I/O. sdk/flags-v2-vectors.json pins every SDK to the same answers. Flags are the parsed
 * (Map) entries of the /v1/flags document.
 */
public final class Flags {
    private Flags() {}

    private static final Pattern RFC3339 = Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})[Tt ](\\d{2}):(\\d{2}):(\\d{2})(\\.\\d+)?(Z|z|[+-]\\d{2}:\\d{2})$");

    /** FNV-1a 64 over salt, flag and subject (each followed by 0xff); top 53 bits as [0, 1). */
    public static double bucket(String salt, String flag, String subject) {
        long h = 0xcbf29ce484222325L;
        for (String part : new String[] {salt, flag, subject}) {
            for (byte b : part.getBytes(StandardCharsets.UTF_8)) h = (h ^ (b & 0xff)) * 0x100000001b3L;
            h = (h ^ 0xff) * 0x100000001b3L;
        }
        return (double) (h >>> 11) / (double) (1L << 53);
    }

    private static boolean num(Object v) { return v instanceof Number; }

    /** JSON equality: numbers by value, never a bool against a number. */
    private static boolean same(Object a, Object b) {
        if (num(a) && num(b)) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        if (num(a) || num(b) || (a instanceof Boolean) != (b instanceof Boolean)) return false;
        return Objects.equals(a, b);
    }

    /** RFC 3339 to Unix ms; null when malformed (the bound is then ignored, like the engine). */
    public static Long parseRfc3339Ms(Object s) {
        if (!(s instanceof String)) return null;
        Matcher m = RFC3339.matcher((String) s);
        if (!m.matches()) return null;
        String frac = m.group(7) == null ? "" : m.group(7).substring(1);
        frac = (frac + "000").substring(0, 3);
        String tz = m.group(8).equalsIgnoreCase("Z") ? "+00:00" : m.group(8);
        try {
            OffsetDateTime t = OffsetDateTime.parse(String.format("%s-%s-%sT%s:%s:%s%s", m.group(1), m.group(2),
                    m.group(3), m.group(4), m.group(5), m.group(6), tz));
            return t.toEpochSecond() * 1000 + Integer.parseInt(frac);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Collections.emptyMap();
    }

    private static List<?> list(Object o) { return o instanceof List ? (List<?>) o : Collections.emptyList(); }

    private static boolean anyIn(Object actual, List<?> wants) {
        List<?> xs = actual instanceof List ? (List<?>) actual : Collections.singletonList(actual);
        for (Object x : xs) for (Object w : wants) if (same(x, w)) return true;
        return false;
    }

    /** One targeting condition; a missing attribute only satisfies the negative operators. */
    public static boolean matches(Map<String, Object> c, Map<String, Object> ctx) {
        String attr = String.valueOf(c.getOrDefault("attr", ""));
        String op = String.valueOf(c.getOrDefault("op", ""));
        Object want = c.get("value");
        Object actual;
        if (attr.equals("audience")) actual = list(ctx.get("segments"));
        else if (attr.equals("environment")) actual = ctx.get("environment");
        else if (attr.equals("subject")) actual = ctx.get("subject") == null ? "" : ctx.get("subject");
        else if (attr.startsWith("trait.")) actual = map(ctx.get("traits")).get(attr.substring(6));
        else actual = null;
        boolean missing = actual == null;
        if (op.equals("exists") || op.equals("known")) return !missing;
        if (op.equals("not_exists") || op.equals("unknown")) return missing;
        List<?> wants = want instanceof List ? (List<?>) want : Collections.singletonList(want);
        if (op.equals("not_in") || op.equals("neq")) return missing || !anyIn(actual, wants);
        if (missing) return false;
        switch (op) {
            case "in":
            case "eq":
                return anyIn(actual, wants);
            case "gt":
            case "gte":
            case "lt":
            case "lte": {
                int o;
                if (num(actual) && num(want)) {
                    o = Double.compare(((Number) actual).doubleValue(), ((Number) want).doubleValue());
                } else if (actual instanceof String && want instanceof String) {
                    o = ((String) actual).compareTo((String) want);
                } else {
                    return false;
                }
                if (op.equals("gt")) return o > 0;
                if (op.equals("gte")) return o >= 0;
                if (op.equals("lt")) return o < 0;
                return o <= 0;
            }
            case "contains":
                if (actual instanceof String) return want instanceof String && ((String) actual).contains((String) want);
                if (actual instanceof List) for (Object x : (List<?>) actual) if (same(x, want)) return true;
                return false;
            default:
                return false;
        }
    }

    /** A decision: the variant key, its typed value, and whether it was a random assignment. */
    public static final class Decision {
        public final String variant;
        public final Object value;
        public final boolean exposure;
        public final String reason;

        public Decision(String variant, Object value, boolean exposure, String reason) {
            this.variant = variant;
            this.value = value;
            this.exposure = exposure;
            this.reason = reason;
        }

        Decision withReason(String r) { return new Decision(variant, value, exposure, r); }

        /** {variant, value, exposure}, the shape of the shared vectors. */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("variant", variant);
            m.put("value", value);
            m.put("exposure", exposure);
            return m;
        }
    }

    /**
     * ctx: subject, personalization (Boolean), segments, traits, environment, now (Unix ms, Number;
     * absent = no schedule).
     */
    public static Decision evaluate(Map<String, Object> flag, Map<String, Object> ctx) {
        List<?> variants = list(flag.get("variants"));
        String def = String.valueOf(flag.getOrDefault("default_variant", "control"));
        Decision dflt = decide(variants, def, false);
        double total = 0;
        for (Object v : variants) total += weight(v);
        Object subj = ctx.get("subject");
        String subject = subj == null ? "" : String.valueOf(subj);
        if (!Boolean.TRUE.equals(ctx.get("personalization")) || !Boolean.TRUE.equals(flag.get("enabled"))
                || total == 0 || subject.isEmpty()) return dflt;
        List<?> envs = list(flag.get("environments"));
        if (!envs.isEmpty() && !envs.contains(ctx.get("environment"))) return dflt;
        Object now = ctx.get("now");
        if (now instanceof Number) {
            long n = ((Number) now).longValue();
            Long start = parseRfc3339Ms(flag.get("start_at"));
            Long end = parseRfc3339Ms(flag.get("end_at"));
            if ((start != null && n < start) || (end != null && n >= end)) return dflt;
        }
        String key = String.valueOf(flag.getOrDefault("key", ""));
        for (Object ro : list(flag.get("rules"))) {
            Map<String, Object> r = map(ro);
            boolean all = true;
            for (Object c : list(r.get("conditions"))) {
                if (!matches(map(c), ctx)) {
                    all = false;
                    break;
                }
            }
            if (!all) continue;
            if (r.get("variant") != null) return decide(variants, String.valueOf(r.get("variant")), false);
            return split(variants, key, subject, total, pct(r.get("rollout_pct")), dflt);
        }
        Object aud = flag.get("audience");
        if (aud instanceof String && !((String) aud).isEmpty() && !list(ctx.get("segments")).contains(aud)) return dflt;
        return split(variants, key, subject, total, pct(flag.get("rollout_pct")), dflt);
    }

    private static double pct(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : 100.0; }

    private static double weight(Object v) {
        Object w = map(v).get("weight");
        return w instanceof Number ? ((Number) w).doubleValue() : 0;
    }

    private static Decision decide(List<?> variants, String key, boolean exposure) {
        Object value = null;
        for (Object v : variants) {
            if (key.equals(map(v).get("key"))) {
                value = map(v).get("value");
                break;
            }
        }
        return new Decision(key, value == null ? key : value, exposure, null);
    }

    private static Decision split(List<?> variants, String key, String subject, double total, double pct,
                                  Decision dflt) {
        if (bucket("rollout", key, subject) * 100 >= Math.min(100.0, Math.max(0.0, pct))) return dflt;
        double at = bucket("variant", key, subject) * total;
        for (Object v : variants) {
            double w = weight(v);
            if (at < w) return decide(variants, String.valueOf(map(v).get("key")), true);
            at -= w;
        }
        return dflt;
    }
}
