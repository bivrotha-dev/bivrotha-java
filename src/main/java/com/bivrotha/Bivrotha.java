package com.bivrotha;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;

/**
 * Bivrotha server SDK for Java (JDK only). Mirrors sdk/go and sdk/node.
 *
 * <p>Consent is fail-closed: nothing is sent until {@link #setConsent} is called, and only events
 * whose purpose is granted leave the process. Thread-safe.
 */
public final class Bivrotha {
    public static final String DEFAULT_PURPOSE = "analytics";
    static final String SDK = "bivrotha-java";
    static final String VERSION = "0.1.0";

    private static final Map<String, String> PURPOSES = Map.of(
            "personalization", "PURPOSE_PERSONALIZATION",
            "analytics", "PURPOSE_ANALYTICS",
            "advertising", "PURPOSE_ADVERTISING",
            "recommendations", "PURPOSE_RECOMMENDATIONS",
            "measurement", "PURPOSE_MEASUREMENT",
            "research", "PURPOSE_RESEARCH",
            "security", "PURPOSE_SECURITY",
            "clean_room", "PURPOSE_CLEAN_ROOM");
    private static final DateTimeFormatter ISO_MS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Who an event is about. Either id may be null. */
    public static final class Subject {
        public final String accountId;
        public final String anonymousId;

        public Subject(String accountId, String anonymousId) {
            this.accountId = accountId;
            this.anonymousId = anonymousId;
        }

        public static Subject account(String accountId) { return new Subject(accountId, null); }

        public static Subject anonymous(String anonymousId) { return new Subject(null, anonymousId); }
    }

    public static final class Contact {
        public final String email;
        public final String phone;

        public Contact(String email, String phone) {
            this.email = email;
            this.phone = phone;
        }
    }

    /** One event. A null or empty purpose means {@link #DEFAULT_PURPOSE}. */
    public static final class Event {
        public final String name;
        public final Map<String, Object> props;
        public final Subject subject;
        public final String purpose;

        public Event(String name, Map<String, Object> props, Subject subject, String purpose) {
            this.name = name;
            this.props = props;
            this.subject = subject;
            this.purpose = purpose;
        }

        public Event(String name) { this(name, null, null, null); }
    }

    public static final class RecommendRequest {
        public String subject;
        public String slot;
        public String catalog;
        public int limit;
        public String purpose;
        /** Other body fields sent as-is: strategy, itemId, segmentId, candidateIds, seenIds, filters, rules, fields. */
        public Map<String, Object> extra = new LinkedHashMap<>();

        public RecommendRequest(String slot, String catalog) {
            this.slot = slot;
            this.catalog = catalog;
        }
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String baseUrl = "";
        private String apiKey;
        private String clientId;
        private String clientSecret;
        private String propertyId;
        private int maxRetries = 3;
        private HttpClient http;
        private LongConsumer sleep;

        private Builder() {}

        public Builder baseUrl(String v) { baseUrl = v; return this; }

        public Builder apiKey(String v) { apiKey = v; return this; }

        public Builder clientCredentials(String id, String secret) { clientId = id; clientSecret = secret; return this; }

        /** When set, the API key is a property secret, sent as X-Bivrotha-* headers. */
        public Builder propertyId(String v) { propertyId = v; return this; }

        /** Default 3; 0 or negative disables retries. */
        public Builder maxRetries(int v) { maxRetries = Math.max(0, v); return this; }

        public Builder httpClient(HttpClient v) { http = v; return this; }

        /** Backoff sleeper in milliseconds (tests pass a no-op). */
        public Builder sleep(LongConsumer v) { sleep = v; return this; }

        public Bivrotha build() {
            if (empty(apiKey) && (empty(clientId) || empty(clientSecret))) {
                throw new IllegalArgumentException("bivrotha: apiKey or clientId+clientSecret required");
            }
            return new Bivrotha(this);
        }
    }

    private final String baseUrl;
    private final String apiKey;
    private final String clientId;
    private final String clientSecret;
    private final String propertyId;
    private final int maxRetries;
    private final HttpClient http;
    private final LongConsumer sleep;

    private volatile Set<String> consent; // null = unset = denied
    private String jwt;
    private Instant jwtExp = Instant.EPOCH;

    private Bivrotha(Builder b) {
        baseUrl = b.baseUrl == null ? "" : b.baseUrl.replaceAll("/+$", "");
        apiKey = b.apiKey;
        clientId = b.clientId;
        clientSecret = b.clientSecret;
        propertyId = empty(b.propertyId) ? null : b.propertyId;
        maxRetries = b.maxRetries;
        http = b.http != null ? b.http : HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        sleep = b.sleep != null ? b.sleep : ms -> {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    /** Replaces the granted purposes. Until called, every send is dropped. */
    public void setConsent(String... purposes) {
        Set<String> s = new HashSet<>();
        Collections.addAll(s, purposes);
        consent = Collections.unmodifiableSet(s);
    }

    private boolean allowed(String p) {
        Set<String> c = consent;
        return c != null && c.contains(empty(p) ? DEFAULT_PURPOSE : p);
    }

    /** Lowercases/trims email and reduces phone to E.164-ish. The edge tokenises. */
    public static Contact normalizeContact(Contact c) {
        String email = empty(c.email) ? null : c.email.trim().toLowerCase(java.util.Locale.ROOT);
        String phone = null;
        if (!empty(c.phone)) {
            String d = c.phone.replaceAll("[^\\d+]", "");
            if (d.startsWith("+")) d = "+" + d.substring(1).replace("+", "");
            phone = d;
        }
        return new Contact(email, phone);
    }

    /** UUIDv7 (the edge requires v7 event ids). */
    static String uuid() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        long ms = System.currentTimeMillis();
        for (int i = 0; i < 6; i++) b[i] = (byte) (ms >>> (8 * (5 - i)));
        b[6] = (byte) ((b[6] & 0x0f) | 0x70);
        b[8] = (byte) ((b[8] & 0x3f) | 0x80);
        StringBuilder sb = new StringBuilder(36);
        for (int i = 0; i < 16; i++) {
            if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-');
            sb.append(String.format("%02x", b[i] & 0xff));
        }
        return sb.toString();
    }

    /** Returns false (nothing on the wire) when the purpose is not consented. The idempotency key is reused across retries. */
    public boolean track(Event e) throws IOException {
        if (!allowed(e.purpose)) return false;
        String id = uuid();
        send("POST", "/v1/events", envelope(id, e.name, e.props, e.subject, e.purpose, null), id);
        return true;
    }

    /** Sends only consented events and returns how many. */
    public int batch(List<Event> events) throws IOException {
        List<Object> items = new ArrayList<>();
        for (Event e : events) {
            if (allowed(e.purpose)) items.add(envelope(uuid(), e.name, e.props, e.subject, e.purpose, null));
        }
        if (items.isEmpty()) return 0;
        send("POST", "/v1/batch", Map.of("events", items), uuid());
        return items.size();
    }

    /** Sends the normalised raw contact over TLS; the edge tokenises it. Contact, traits and purpose may be null. */
    public boolean identify(Subject who, Contact contact, Map<String, Object> traits, String purpose) throws IOException {
        if (!allowed(purpose)) return false;
        List<Object> ids = new ArrayList<>();
        if (contact != null) {
            Contact n = normalizeContact(contact);
            if (!empty(n.email)) ids.add(ident("email", n.email));
            if (!empty(n.phone)) ids.add(ident("phone", n.phone));
        }
        String id = uuid();
        send("POST", "/v1/identify", envelope(id, "identify", traits, who, purpose, ids), id);
        return true;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> features(String subject, List<String> patterns, String purpose) throws IOException {
        String path = "/v1/profiles/" + enc(subject).replace("+", "%20") + "/features?names="
                + enc(String.join(",", patterns)) + "&purpose=" + enc(purpose == null ? "" : purpose);
        return (Map<String, Object>) send("GET", path, null, null);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> recommend(RecommendRequest r) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>(r.extra);
        if (!empty(r.subject)) body.put("subject", r.subject);
        if (!empty(r.slot)) body.put("slot", r.slot);
        if (!empty(r.catalog)) body.put("catalog", r.catalog);
        if (r.limit != 0) body.put("limit", r.limit);
        if (!empty(r.purpose)) body.put("purpose", r.purpose);
        return (Map<String, Object>) send("POST", "/v1/recommend", body, null);
    }

    private static Map<String, Object> ident(String kind, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("value", value);
        return m;
    }

    /** Builds the proto-JSON event.v1.Envelope. The scoped id falls back to account/anonymous id, then the event id. */
    private static Map<String, Object> envelope(String id, String name, Map<String, Object> props, Subject who,
                                                String purpose, List<Object> ids) {
        if (empty(purpose)) purpose = DEFAULT_PURPOSE;
        purpose = PURPOSES.getOrDefault(purpose, purpose);
        String account = who == null ? null : who.accountId;
        String anon = who == null ? null : who.anonymousId;
        String scoped = !empty(anon) ? anon : !empty(account) ? account : id;

        Map<String, Object> subject = new LinkedHashMap<>();
        subject.put("propertyIdScoped", scoped);
        if (!empty(account)) subject.put("accountId", account);
        if (ids != null && !ids.isEmpty()) subject.put("identifiers", ids);

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("eventId", id);
        if (!empty(name)) env.put("eventName", name);
        env.put("schemaVersion", 1);
        env.put("occurredAt", ISO_MS.format(Instant.now()));
        env.put("subject", subject);
        env.put("purposes", List.of(purpose));
        if (props != null && !props.isEmpty()) env.put("attributes", props);
        env.put("provenance", Map.of("sdk", SDK, "sdkVersion", VERSION));
        return env;
    }

    private synchronized String token() throws IOException {
        if (!empty(apiKey)) return apiKey;
        if (jwt != null && Instant.now().plusSeconds(30).isBefore(jwtExp)) return jwt;
        String form = "client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret) + "&grant_type=client_credentials";
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/oauth/token"))
                .timeout(Duration.ofSeconds(10))
                .header("content-type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        HttpResponse<String> res = exchange(req);
        if (res.statusCode() >= 300) throw new BivrothaException(res.statusCode(), "token request failed");
        Object parsed;
        try {
            parsed = Json.parse(res.body());
        } catch (IllegalArgumentException e) {
            throw new IOException("bivrotha: bad token response", e);
        }
        if (!(parsed instanceof Map)) throw new IOException("bivrotha: bad token response");
        Map<?, ?> j = (Map<?, ?>) parsed;
        Object exp = j.get("expires_in");
        jwt = String.valueOf(j.get("access_token"));
        jwtExp = Instant.now().plusSeconds(exp instanceof Number ? ((Number) exp).longValue() : 0);
        return jwt;
    }

    private Object send(String method, String path, Object body, String idem) throws IOException {
        String payload = body == null ? null : Json.write(body);
        for (int attempt = 0; ; attempt++) {
            boolean last = attempt >= maxRetries;
            HttpResponse<String> res;
            try {
                res = once(method, path, payload, idem);
            } catch (InterruptedIOException e) {
                throw e;
            } catch (BivrothaException e) {
                if (last || !(e.status() == 429 || e.status() >= 500)) throw e;
                res = null;
            } catch (IOException e) {
                if (last) throw e;
                res = null;
            }
            if (res != null) {
                int status = res.statusCode();
                if (status < 300) {
                    String raw = res.body();
                    if (status == 204 || raw == null || raw.isEmpty()) return null;
                    try {
                        return Json.parse(raw);
                    } catch (IllegalArgumentException e) {
                        return null; // writes ignore the body; reads of a non-JSON 2xx yield null
                    }
                }
                if (!(status == 429 || status >= 500) || last) throw new BivrothaException(status, res.body());
            }
            sleep.accept((long) (ThreadLocalRandom.current().nextDouble() * Math.min(5000, 100 * Math.pow(2, attempt))));
        }
    }

    private HttpResponse<String> once(String method, String path, String payload, String idem) throws IOException {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(10));
        if (propertyId != null) {
            req.header("x-bivrotha-property", propertyId).header("x-bivrotha-secret", apiKey);
        } else {
            req.header("authorization", "Bearer " + token());
        }
        if (payload != null) req.header("content-type", "application/json");
        if (idem != null) req.header("idempotency-key", idem);
        req.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        return exchange(req.build());
    }

    private HttpResponse<String> exchange(HttpRequest req) throws IOException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("bivrotha: interrupted");
        }
    }

    private static String enc(String s) { return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8); }

    private static boolean empty(String s) { return s == null || s.isEmpty(); }
}
