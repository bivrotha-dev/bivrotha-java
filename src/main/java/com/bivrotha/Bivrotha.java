package com.bivrotha;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Bivrotha server SDK for Java (JDK only). Mirrors sdk/go and sdk/node.
 *
 * <p>Consent is fail-closed: nothing is sent until {@link #setConsent} is called, and only events
 * whose purpose is granted leave the process. Thread-safe.
 */
public final class Bivrotha implements AdminGen {
    public static final String DEFAULT_PURPOSE = "analytics";
    /** Client credentials are exchanged at the management app, not the edge (C7). */
    public static final String DEFAULT_TOKEN_URL = "https://app.bivrotha.com/api/oauth/token";
    static final String SDK = "bivrotha-java";
    static final String VERSION = "0.4.1";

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
        /** W3C trace context (DX-107); sent only when valid, else the request's (see {@link #requestTraceparent}). */
        public final String traceparent;

        public Event(String name, Map<String, Object> props, Subject subject, String purpose, String traceparent) {
            this.name = name;
            this.props = props;
            this.subject = subject;
            this.purpose = purpose;
            this.traceparent = traceparent;
        }

        public Event(String name, Map<String, Object> props, Subject subject, String purpose) {
            this(name, props, subject, purpose, null);
        }

        public Event(String name) { this(name, null, null, null); }
    }

    public static final class RecommendRequest {
        public String subject;
        public String slot;
        public String catalog;
        public int limit;
        public String purpose;
        /**
         * Other body fields sent as-is: strategy, itemId, segmentId, candidateIds, candidates, seenIds, filters,
         * rules, fields. candidates is a list of maps {id, brand, size, category, price (number or
         * {amount, currency})}; the response's "removed" lists {id, reason} for candidates left out.
         */
        public Map<String, Object> extra = new LinkedHashMap<>();

        public RecommendRequest(String slot, String catalog) {
            this.slot = slot;
            this.catalog = catalog;
        }
    }

    public static Builder builder() { return new Builder(); }

    /** Used when neither baseUrl nor BIVROTHA_EDGE_URL is set. */
    public static final String DEFAULT_EDGE_URL = "https://edge.bivrotha.com";

    /**
     * The variables the CLI, the MCP server and every server SDK share (CLI-1): BIVROTHA_name
     * wins; NET_name is the deprecated pre-rename spelling. Empty counts as unset; null if none.
     */
    public static String envDefault(String name) {
        return envDefault(name, System::getenv);
    }

    static String envDefault(String name, java.util.function.UnaryOperator<String> env) {
        java.util.List<String> keys = new java.util.ArrayList<>();
        keys.add("BIVROTHA_" + name);
        keys.add("NET_" + name);
        if (name.equals("TOKEN")) keys.add("NET_API_TOKEN");
        for (String k : keys) {
            String v = env.apply(k);
            if (v != null && !v.isEmpty()) return v;
        }
        return null;
    }

    public static final class Builder {
        private String baseUrl = "";
        private String apiKey;
        private String clientId;
        private String clientSecret;
        private String propertyId;
        private int maxRetries = 3;
        private HttpClient http;
        private LongConsumer sleep;
        private String tokenUrl = DEFAULT_TOKEN_URL;
        private Duration flagsTtl = Duration.ofSeconds(30);
        private String environment;
        private java.nio.file.Path offlineDir;
        private String org;

        private Builder() {}

        /** Client-credentials endpoint; default {@link #DEFAULT_TOKEN_URL}. */
        public Builder tokenUrl(String v) { tokenUrl = v; return this; }
        /** How long the flag ruleset is cached before an ETag re-read; default 30 s. */
        public Builder flagsTtl(Duration v) { flagsTtl = v; return this; }
        /** Overrides the property environment in the flag document; also the data space of management calls (?environment=, prod is not sent). */
        public Builder environment(String v) { environment = v; return this; }
        /** Keeps sends that fail transiently in an outbox file here, replayed in order. */
        public Builder offlineDir(java.nio.file.Path v) { offlineDir = v; return this; }
        /** Sent as ?orgId on management calls, for tokens that reach several orgs; default BIVROTHA_ORG. */
        public Builder org(String v) { org = v; return this; }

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
            // Unset baseUrl, apiKey and propertyId come from the variables the CLI reads.
            if (empty(baseUrl)) baseUrl = envDefault("EDGE_URL");
            if (empty(baseUrl)) baseUrl = DEFAULT_EDGE_URL;
            if (empty(apiKey) && empty(clientId)) apiKey = envDefault("API_KEY");
            if (empty(propertyId)) propertyId = envDefault("PROPERTY_ID");
            if (empty(org)) org = envDefault("ORG");
            if (empty(apiKey) && (empty(clientId) || empty(clientSecret))) {
                throw new IllegalArgumentException("bivrotha: apiKey or clientId+clientSecret required");
            }
            // Credential kind by prefix (DX-11): a server SDK takes a bvk_ secret key. Never prints the key.
            if (!empty(apiKey) && !apiKey.startsWith("bvk_")) {
                System.err.println("bivrotha: apiKey: expected a bvk_ secret key");
            }
            return new Bivrotha(this);
        }
    }

    private final String baseUrl;
    private final String apiKey;
    private final String clientId;
    private final String clientSecret;
    private final String propertyId;
    private final String org;
    private final int maxRetries;
    private final HttpClient http;
    private final LongConsumer sleep;

    private volatile Set<String> consent; // null = unset = denied
    private String jwt;
    private final String tokenUrl;
    private final Duration flagsTtl;
    private final String environment;
    private final java.nio.file.Path outbox;
    // flags, environment, etag, fetched at (nanoTime)
    private volatile Object[] flags;
    private final Map<String, Boolean> exposed = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 50_000; }
            });
    private Instant jwtExp = Instant.EPOCH;

    private Bivrotha(Builder b) {
        baseUrl = b.baseUrl == null ? "" : b.baseUrl.replaceAll("/+$", "");
        apiKey = b.apiKey;
        clientId = b.clientId;
        clientSecret = b.clientSecret;
        propertyId = empty(b.propertyId) ? null : b.propertyId;
        org = b.org;
        tokenUrl = b.tokenUrl;
        flagsTtl = b.flagsTtl;
        environment = b.environment;
        outbox = b.offlineDir == null ? null : b.offlineDir.resolve("bivrotha-outbox.jsonl");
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

    private static final byte[] DNS_NAMESPACE = java.nio.ByteBuffer.allocate(16)
            .putLong(0x6ba7b8109dad11d1L).putLong(0x80b400c04fd430c8L).array();
    private static final Pattern TRACEPARENT =
            Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$");
    private static final ThreadLocal<String> REQUEST_TRACEPARENT = new ThreadLocal<>();

    // RFC 4122 name-based UUID, version 5: SHA-1 of the namespace bytes followed by the name.
    private static byte[] uuid5(byte[] namespace, String name) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(namespace);
            md.update(name.getBytes(StandardCharsets.UTF_8));
            byte[] id = java.util.Arrays.copyOf(md.digest(), 16);
            id[6] = (byte) ((id[6] & 0x0f) | 0x50);
            id[8] = (byte) ((id[8] & 0x3f) | 0x80);
            return id;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-1 is mandatory in every JDK
        }
    }

    /**
     * A deterministic event id (EV-18): a UUIDv5 whose namespace is UUIDv5(DNS namespace, namespace) and
     * whose name is the parts joined with U+001F, as UTF-8. Use the ids of the fact itself as the parts,
     * so every system that reports the fact derives the same id. Parts must not contain U+001F.
     */
    public static String eventIdFrom(String namespace, String... parts) {
        if (empty(namespace)) throw new IllegalArgumentException("eventIdFrom: namespace must be a non-empty string");
        byte[] b = uuid5(uuid5(DNS_NAMESPACE, namespace), String.join("\u001f", parts));
        StringBuilder sb = new StringBuilder(36);
        for (int i = 0; i < 16; i++) {
            if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-');
            sb.append(String.format("%02x", b[i] & 0xff));
        }
        return sb.toString();
    }

    /** The traceparent when it is valid W3C trace context (lowercase hex, version not ff, ids not all zero), else null. */
    public static String validTraceparent(String v) {
        if (v == null) return null;
        Matcher m = TRACEPARENT.matcher(v);
        if (!m.matches() || v.startsWith("ff-")) return null;
        if (m.group(1).chars().allMatch(c -> c == '0') || m.group(2).chars().allMatch(c -> c == '0')) return null;
        return v;
    }

    /** Closes a {@link #requestTraceparent} scope. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Attaches the incoming request's traceparent header to every event tracked on this thread until the
     * scope is closed (try-with-resources); a per-event traceparent wins, an invalid header is ignored.
     */
    public static Scope requestTraceparent(String header) {
        String prev = REQUEST_TRACEPARENT.get();
        REQUEST_TRACEPARENT.set(header);
        return () -> {
            if (prev == null) REQUEST_TRACEPARENT.remove();
            else REQUEST_TRACEPARENT.set(prev);
        };
    }

    private static void trace(Map<String, Object> env, String perEvent) {
        String t = validTraceparent(perEvent);
        if (t == null) t = validTraceparent(REQUEST_TRACEPARENT.get());
        if (t != null) env.put("traceparent", t);
    }

    /**
     * Fields shared by the events of one batch, sent once (EV-20) and applied by the edge to each event
     * that lacks them. Every field is optional (null = not sent). This client always sends its own
     * purposes and provenance, so use defaults for context, consentRef and sentAt.
     */
    public static final class BatchDefaults {
        public Map<String, Object> subject;
        public List<String> purposes;
        public Map<String, Object> context;
        /** Client clock at send time (RFC 3339); the edge removes the clock skew from every occurredAt. */
        public String sentAt;
        public String consentRef;
        public Map<String, String> provenance;
        public Boolean test;

        Map<String, Object> toWire() {
            Map<String, Object> m = new LinkedHashMap<>();
            if (subject != null) m.put("subject", subject);
            if (purposes != null) {
                List<String> ps = new ArrayList<>();
                for (String p : purposes) ps.add(PURPOSES.getOrDefault(p, p));
                m.put("purposes", ps);
            }
            if (context != null) m.put("context", context);
            if (sentAt != null) m.put("sentAt", sentAt);
            if (consentRef != null) m.put("consentRef", consentRef);
            if (provenance != null) m.put("provenance", provenance);
            if (test != null) m.put("test", test);
            return m;
        }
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
        deliver(Routes.EVENTS, envelope(id, e.name, e.props, e.subject, e.purpose, null, e.traceparent), id);
        return true;
    }

    /**
     * Sends e now with ?wait=processed (EV-19) and returns its fate: {fate, reached, waitedMs, skipped?,
     * receipts}. reached false means the wait ran out and the event is still queued; skipped "busy" that the
     * edge did not wait. null (nothing sent) without consent. timeoutMs 100 to 10000, or 0 for the edge
     * default (2000). Not kept offline: the answer is the point.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> waitProcessed(Event e, int timeoutMs) throws IOException {
        if (!allowed(e.purpose)) return null;
        String id = uuid();
        String path = Routes.EVENTS + "?wait=processed" + (timeoutMs > 0 ? "&timeoutMs=" + timeoutMs : "");
        Object r = send("POST", path, envelope(id, e.name, e.props, e.subject, e.purpose, null, e.traceparent), id,
                timeoutMs > 0 ? timeoutMs : 2000);
        Map<String, Object> receipts = r instanceof Map ? (Map<String, Object>) r : new LinkedHashMap<>();
        Object evs = receipts.get("events");
        Object first = evs instanceof List && !((List<?>) evs).isEmpty() ? ((List<?>) evs).get(0) : null;
        Object w = receipts.get("wait");
        Map<?, ?> wait = w instanceof Map ? (Map<?, ?>) w : Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fate", first instanceof Map ? ((Map<?, ?>) first).get("fate") : null);
        out.put("reached", Boolean.TRUE.equals(wait.get("reached")));
        out.put("waitedMs", wait.get("waitedMs") instanceof Number ? wait.get("waitedMs") : 0);
        if (wait.get("skipped") != null) out.put("skipped", wait.get("skipped"));
        out.put("receipts", receipts);
        return out;
    }

    /** Sends only consented events and returns how many. */
    public int batch(List<Event> events) throws IOException {
        return batch(events, null);
    }

    /** {@link #batch(List)} with fields the events share, sent once in {@code defaults} (EV-20); null for none. */
    public int batch(List<Event> events, BatchDefaults defaults) throws IOException {
        Map<String, Object> body = batchBody(events, defaults);
        if (body == null) return 0;
        deliver(Routes.BATCH, body, uuid());
        return ((List<?>) body.get("events")).size();
    }

    /**
     * Like {@link #batch(List, BatchDefaults)} but returns the edge's receipts (not kept offline), or null when
     * no event is consented. Read them with {@link #replayed} and {@link #payloadMismatches}; a duplicate
     * entry of {@code events} carries payloadMatches, duplicateOf and firstReceivedAt.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> batchReceipts(List<Event> events, BatchDefaults defaults) throws IOException {
        Map<String, Object> body = batchBody(events, defaults);
        if (body == null) return null;
        Object r = send("POST", Routes.BATCH, body, uuid());
        return r instanceof Map ? (Map<String, Object>) r : new LinkedHashMap<>();
    }

    /** true when every event of the request was a duplicate: a retry of a request that already landed. */
    public static boolean replayed(Map<String, Object> receipts) {
        return receipts != null && Boolean.TRUE.equals(receipts.get("replayed"));
    }

    /** How many duplicates carry a body that differs from the first one (0 when the edge sent none). */
    public static int payloadMismatches(Map<String, Object> receipts) {
        Object n = receipts == null ? null : receipts.get("payloadMismatches");
        return n instanceof Number ? ((Number) n).intValue() : 0;
    }

    private Map<String, Object> batchBody(List<Event> events, BatchDefaults defaults) {
        List<Object> items = new ArrayList<>();
        for (Event e : events) {
            if (allowed(e.purpose)) items.add(envelope(uuid(), e.name, e.props, e.subject, e.purpose, null, e.traceparent));
        }
        if (items.isEmpty()) return null;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("events", items);
        if (defaults != null) body.put("defaults", defaults.toWire());
        return body;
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
        deliver(Routes.IDENTIFY, envelope(id, "identify", traits, who, purpose, ids, null), id);
        return true;
    }

    /**
     * Withdraws purposes (all when null) for subject: collection stops and derived data is
     * dropped. erase also deletes the subject's raw events, like a deletion request.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> revoke(String subject, List<String> purposes, boolean erase) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subject", subject);
        if (purposes != null) {
            List<String> ps = new ArrayList<>();
            for (String p : purposes) ps.add(PURPOSES.getOrDefault(p, p));
            body.put("purposes", ps);
        }
        if (erase) body.put("erase", true);
        return (Map<String, Object>) send("POST", Routes.CONSENT_REVOKE, body, uuid());
    }

    /** Stored consent of the person the subject belongs to: GET /v1/consent/{subject} (all linked ids). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getConsent(String subject) throws IOException {
        return (Map<String, Object>) send("GET", Routes.CONSENT.replace("{subject}", enc(subject)), null, null);
    }

    private static boolean transientFailure(IOException e) {
        return !(e instanceof BivrothaException) || ((BivrothaException) e).retryable();
    }

    /** POST with retries; with an offline dir a transient failure is kept on disk instead of thrown. */
    private void deliver(String path, Object body, String idem) throws IOException {
        try {
            send("POST", path, body, idem);
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException e) {
            if (outbox == null || !transientFailure(e)) throw e;
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("path", path);
            it.put("body", body);
            it.put("idem", idem);
            synchronized (this) {
                java.nio.file.Files.writeString(outbox, Json.write(it) + "\n", StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
            return;
        }
        flushOffline();
    }

    /**
     * Replays the offline outbox in order; stops at the first transient failure. A permanent 4xx
     * drops that entry. Returns how many entries are still waiting.
     */
    public synchronized int flushOffline() throws IOException {
        if (outbox == null || !java.nio.file.Files.exists(outbox)) return 0;
        List<String> lines = java.nio.file.Files.readAllLines(outbox, StandardCharsets.UTF_8);
        List<String> left = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) continue;
            Map<?, ?> it = (Map<?, ?>) Json.parse(line);
            try {
                send("POST", (String) it.get("path"), it.get("body"), (String) it.get("idem"));
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException e) {
                if (!transientFailure(e)) continue;
                left = lines.subList(i, lines.size());
                break;
            }
        }
        java.nio.file.Path tmp = outbox.resolveSibling("bivrotha-outbox.jsonl.tmp");
        java.nio.file.Files.write(tmp, left, StandardCharsets.UTF_8);
        java.nio.file.Files.move(tmp, outbox, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return (int) left.stream().filter(l -> !l.isBlank()).count();
    }

    /** Fetches the flag document now (conditional on the last ETag). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> refreshFlags() throws IOException {
        Object[] cur = flags;
        HttpRequest.Builder req = authorize(HttpRequest.newBuilder(URI.create(baseUrl + Routes.FLAGS))
                .timeout(Duration.ofSeconds(10)).GET());
        if (cur != null && !empty((String) cur[2])) req.header("if-none-match", (String) cur[2]);
        HttpResponse<String> res = exchange(req.build());
        if (res.statusCode() == 304 && cur != null) {
            flags = new Object[] {cur[0], cur[1], cur[2], System.nanoTime()};
            return (Map<String, Object>) cur[0];
        }
        if (res.statusCode() >= 300) throw BivrothaException.of(res.statusCode(), res.body());
        Object doc;
        try {
            doc = Json.parse(res.body());
        } catch (IllegalArgumentException e) {
            throw new IOException("bivrotha: bad flag document", e);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        Map<?, ?> d = doc instanceof Map ? (Map<?, ?>) doc : Map.of();
        if (d.get("flags") instanceof List) {
            for (Object f : (List<?>) d.get("flags")) if (f instanceof Map) m.put(String.valueOf(((Map<?, ?>) f).get("key")), f);
        }
        flags = new Object[] {m, d.get("environment"), res.headers().firstValue("etag").orElse(""), System.nanoTime()};
        return m;
    }

    /**
     * Evaluates key locally for subject (the account id once known, so the variant is the same on
     * every device). Without the personalization purpose or for an unknown flag: the fallback
     * (null means "control"). One $exposure event is tracked per subject, flag and variant.
     */
    @SuppressWarnings("unchecked")
    public Flags.Decision flagDecision(String key, String subject, List<String> segments,
                                       Map<String, Object> traits, String fallback) {
        String fb = fallback == null ? "control" : fallback;
        if (!allowed("personalization")) return new Flags.Decision(fb, fb, false, "no_consent");
        Object[] cur = flags;
        if (cur == null || System.nanoTime() - (long) cur[3] >= flagsTtl.toNanos()) {
            try {
                refreshFlags();
            } catch (IOException | RuntimeException e) {
                if (cur == null) return new Flags.Decision(fb, fb, false, "unknown_flag");
            }
            cur = flags;
        }
        Object f = ((Map<String, Object>) cur[0]).get(key);
        if (!(f instanceof Map)) return new Flags.Decision(fb, fb, false, "unknown_flag");
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("subject", subject);
        ctx.put("personalization", true);
        ctx.put("segments", segments == null ? List.of() : segments);
        ctx.put("traits", traits == null ? Map.of() : traits);
        ctx.put("environment", environment != null ? environment : cur[1]);
        ctx.put("now", System.currentTimeMillis());
        Flags.Decision d = Flags.evaluate((Map<String, Object>) f, ctx);
        if (d.exposure && !empty(subject)) {
            Object ep = ((Map<String, Object>) f).get("epoch");
            expose(key, d.variant, subject, ep instanceof Number ? ((Number) ep).longValue() : 0L);
        }
        return d.withReason(d.exposure ? "evaluated" : "default");
    }

    /** The variant key; see {@link #flagDecision}. */
    public String flag(String key, String subject) { return flagDecision(key, subject, null, null, null).variant; }

    /** Typed value: fallback without consent, for an unknown flag or a value of another type. */
    @SuppressWarnings("unchecked")
    public <T> T flagValue(String key, String subject, T fallback, Class<T> type) {
        Flags.Decision d = flagDecision(key, subject, null, null, null);
        boolean ok = "evaluated".equals(d.reason) || "default".equals(d.reason);
        if (!ok || d.value == null) return fallback;
        if (Number.class.isAssignableFrom(type) && d.value instanceof Number) {
            Number n = (Number) d.value;
            if (type == Double.class) return (T) Double.valueOf(n.doubleValue());
            if (type == Long.class) return (T) Long.valueOf(n.longValue());
            if (type == Integer.class) return (T) Integer.valueOf(n.intValue());
        }
        return type.isInstance(d.value) ? type.cast(d.value) : fallback;
    }

    /** AJ-83: the epoch is raised when an experiment on the flag starts or resumes; a new one sends again. */
    private void expose(String key, String variant, String subject, long epoch) {
        String k = key + "\u0000" + variant + "\u0000" + subject + "\u0000" + epoch;
        if (exposed.putIfAbsent(k, true) != null) return;
        try {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("flag", key);
            props.put("variant", variant);
            track(new Event("$exposure", props, Subject.anonymous(subject), null));
        } catch (IOException | RuntimeException e) {
            // an exposure must never break the caller's request
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> features(String subject, List<String> patterns, String purpose) throws IOException {
        String path = subjectPath(Routes.PROFILE_FEATURES, subject) + "?keys="
                + enc(String.join(",", patterns)) + "&purpose=" + enc(purpose == null ? "" : purpose);
        return (Map<String, Object>) send("GET", path, null, null);
    }

    /**
     * The profile document (PRO-1); an unknown subject is {known: false}, not an error.
     * include and keys (null = all) narrow it; explain adds why each value is there (PRO-4).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> profile(String subject, String purpose, List<String> include,
                                       List<String> keys, boolean explain) throws IOException {
        StringBuilder q = new StringBuilder("?purpose=")
                .append(enc(empty(purpose) ? "personalization" : purpose));
        if (include != null && !include.isEmpty()) {
            q.append("&include=").append(enc(String.join(",", include)));
        }
        if (keys != null && !keys.isEmpty()) q.append("&keys=").append(enc(String.join(",", keys)));
        if (explain) q.append("&explain=1");
        try {
            Object out = send("GET", subjectPath(Routes.PROFILE, subject) + q, null, null);
            return out == null ? new LinkedHashMap<>() : (Map<String, Object>) out;
        } catch (BivrothaException e) {
            if (e.status() == 404) return Map.of("known", false);
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> getPreferences(String subject) throws IOException {
        String path = subjectPath(Routes.PROFILE_PREFERENCES, subject);
        return (Map<String, Object>) send("GET", path, null, null);
    }

    /** Stated preferences (PREF-1); a null value clears that key. Needs personalization. */
    public boolean setPreferences(String subject, Map<String, Object> values) throws IOException {
        if (!allowed("personalization")) return false;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("values", values);
        send("PUT", subjectPath(Routes.PROFILE_PREFERENCES, subject), body, uuid());
        return true;
    }

    /** Sets the {@code sizes} preference: the person's sizes per garment domain and sizing system. */
    public boolean setSizes(String subject, List<SizeEntry> sizes) throws IOException {
        List<Object> list = new ArrayList<>();
        for (SizeEntry s : sizes) list.add(s.toMap());
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("sizes", list);
        return setPreferences(subject, values);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> clearPreferences(String subject) throws IOException {
        String path = subjectPath(Routes.PROFILE_PREFERENCES, subject);
        return (Map<String, Object>) send("DELETE", path, null, null);
    }

    /**
     * Joins an anonymous id to an account at login (ID-2) and says what happened: profileId,
     * merged, accountWasKnown, eventsMoved. null without consent for purpose; a shared-device
     * clash throws BivrothaException 409 identity_conflict.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> alias(String anonymousId, String accountId, String purpose)
            throws IOException {
        if (!allowed(empty(purpose) ? "personalization" : purpose)) return null;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("anonymousId", anonymousId);
        body.put("accountId", accountId);
        return (Map<String, Object>) send("POST", Routes.ALIAS, body, null);
    }

    /**
     * Joins many anonymous ids to accounts (POST /v1/alias/batch), 1000 pairs per request (longer lists are
     * sent in chunks, row {@code index} counting over the whole list). Each pair is a map with anonymousId,
     * accountId and optionally observedAt (String or Instant; not in the future). Each pair is answered on
     * its own, so a conflict in one never fails the others; with dryRun nothing is changed. Returns
     * {results, counts, dryRun}; null (nothing sent) without consent for purpose (default personalization).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> aliasBatch(List<Map<String, Object>> pairs, boolean dryRun, String purpose)
            throws IOException {
        if (!allowed(empty(purpose) ? "personalization" : purpose)) return null;
        List<Object> rows = new ArrayList<>();
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String k : List.of("merged", "linked", "noop", "denied", "conflict", "frozen", "invalid")) counts.put(k, 0L);
        for (int i = 0; i < pairs.size(); i += 1000) {
            List<Object> chunk = new ArrayList<>();
            for (Map<String, Object> p : pairs.subList(i, Math.min(pairs.size(), i + 1000))) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("anonymousId", p.get("anonymousId"));
                w.put("accountId", p.get("accountId"));
                if (p.get("observedAt") != null) w.put("observedAt", p.get("observedAt").toString());
                chunk.add(w);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("pairs", chunk);
            if (dryRun) body.put("dryRun", true);
            Object o = send("POST", Routes.ALIAS_BATCH, body, null);
            Map<String, Object> r = o instanceof Map ? (Map<String, Object>) o : Map.of();
            if (r.get("results") instanceof List) {
                for (Object row : (List<?>) r.get("results")) {
                    Map<String, Object> x = new LinkedHashMap<>((Map<String, Object>) row);
                    Object ix = x.get("index");
                    x.put("index", (ix instanceof Number ? ((Number) ix).longValue() : 0L) + i);
                    rows.add(x);
                }
            }
            if (r.get("counts") instanceof Map) {
                for (Map.Entry<String, Object> c : ((Map<String, Object>) r.get("counts")).entrySet()) {
                    if (c.getValue() instanceof Number) {
                        counts.merge(c.getKey(), ((Number) c.getValue()).longValue(), (a, b) -> (Long) a + (Long) b);
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("results", rows);
        out.put("counts", counts);
        out.put("dryRun", dryRun);
        return out;
    }

    /** Did it arrive: {event: {id, status, reason, ...}}. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> eventFate(String eventId) throws IOException {
        String path = Routes.EVENT_FATE.replace("{id}", enc(eventId).replace("+", "%20"));
        return (Map<String, Object>) send("GET", path, null, null);
    }

    /** Newest events of the property in any lane, by status and subject (P0-3); nulls left out. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> recentEvents(String status, String subject, Integer limit)
            throws IOException {
        StringBuilder q = new StringBuilder();
        if (status != null) q.append("&status=").append(enc(status));
        if (subject != null) q.append("&subject=").append(enc(subject));
        if (limit != null) q.append("&limit=").append(limit);
        String path = Routes.EVENTS + (q.length() == 0 ? "" : "?" + q.substring(1));
        return (Map<String, Object>) send("GET", path, null, null);
    }

    /** Changes after {@code after} (PRO-10): {changes, next}. names "legacy": segment_* kinds. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> changes(String after, String subject, Integer limit, String names)
            throws IOException {
        String path = Routes.PROFILE_CHANGES + "?" + changeQuery(after, subject, names)
                + (limit == null ? "" : "&limit=" + limit);
        return (Map<String, Object>) send("GET", path, null, null);
    }

    /**
     * Follows the SSE change stream, calling onChange per change, reconnecting from the last id
     * with jittered backoff until stop returns true. A 4xx other than 429 throws.
     */
    @SuppressWarnings("unchecked")
    public void changeStream(String after, String subject, String names,
                             java.util.function.Consumer<Map<String, Object>> onChange,
                             java.util.function.BooleanSupplier stop) throws IOException {
        long backoff = 1000;
        while (!stop.getAsBoolean()) {
            String url = baseUrl + Routes.PROFILE_CHANGES_STREAM + "?"
                    + changeQuery(after, subject, names);
            HttpRequest req = authorize(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(90)).header("accept", "text/event-stream"))
                    .GET().build();
            try {
                HttpResponse<java.io.InputStream> res =
                        http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                int code = res.statusCode();
                try (java.io.Reader r =
                        new java.io.InputStreamReader(res.body(), StandardCharsets.UTF_8)) {
                    if (code >= 400 && code < 500 && code != 429) {
                        StringBuilder b = new StringBuilder();
                        char[] cb = new char[4096];
                        for (int n; (n = r.read(cb)) > 0; ) b.append(cb, 0, n);
                        throw BivrothaException.of(code, b.toString());
                    }
                    Sse parser = new Sse();
                    char[] cb = new char[8192];
                    for (int n; code == 200 && !stop.getAsBoolean() && (n = r.read(cb)) > 0; ) {
                        for (Sse.Event ev : parser.feed(new String(cb, 0, n))) {
                            if (!ev.event.equals("change")) continue;
                            Map<String, Object> ch = (Map<String, Object>) Json.parse(ev.data);
                            after = !ev.id.isEmpty() ? ev.id : String.valueOf(ch.get("id"));
                            backoff = 1000;
                            onChange.accept(ch);
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("bivrotha: interrupted");
            } catch (BivrothaException e) {
                throw e;
            } catch (IOException e) {
                // reconnect below
            }
            if (stop.getAsBoolean()) return;
            sleep.accept(backoff / 2 + (long) (ThreadLocalRandom.current().nextDouble() * backoff));
            backoff = Math.min(backoff * 2, 30000);
        }
    }

    private static String changeQuery(String after, String subject, String names) {
        StringBuilder q = new StringBuilder();
        if (after != null) q.append("&after=").append(enc(after));
        if (subject != null) q.append("&subject=").append(enc(subject));
        if (names != null) q.append("&names=").append(enc(names));
        return q.length() == 0 ? "" : q.substring(1);
    }

    private static String subjectPath(String route, String subject) {
        return route.replace("{subject}", enc(subject).replace("+", "%20"));
    }

    /**
     * Mints a visitor token (PRO-6) for the anonymous visitor this server served; the browser
     * sends it as X-Bivrotha-Visitor to read or change only that visitor's profile. Returns
     * token, header, subject and expiresAt. ttlSeconds: 60 to 2592000, or 0 for the default (24h).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> visitorToken(String subject, int ttlSeconds) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subject", subject);
        if (ttlSeconds > 0) body.put("ttlSeconds", ttlSeconds);
        return (Map<String, Object>) send("POST", Routes.VISITOR_TOKENS, body, null);
    }

    /** Who or what set each preference value (stated, inferred or network), newest first. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> preferenceHistory(String subject, int limit) throws IOException {
        String path = subjectPath(Routes.PREFERENCE_HISTORY, subject) + "?limit=" + limit;
        return (Map<String, Object>) send("GET", path, null, null);
    }

    /**
     * Account or group profile (PRO-12). {@code update} keys: kind, traits, members, addMembers,
     * removeMembers (members are maps with subject and role). Traits merge; members replaces.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> setGroup(String groupId, Map<String, Object> update)
            throws IOException {
        String path = Routes.GROUP.replace("{group}", enc(groupId).replace("+", "%20"));
        return (Map<String, Object>) send("PUT", path, update, null);
    }

    /** The group rolled up from its members' consent-gated documents; nulls are left out. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getGroup(String groupId, String purpose, String after, Integer limit)
            throws IOException {
        StringBuilder q = new StringBuilder();
        if (purpose != null) q.append("&purpose=").append(enc(purpose));
        if (after != null) q.append("&after=").append(enc(after));
        if (limit != null) q.append("&limit=").append(limit);
        String path = Routes.GROUP.replace("{group}", enc(groupId).replace("+", "%20"))
                + (q.length() == 0 ? "" : "?" + q.substring(1));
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
        return (Map<String, Object>) send("POST", Routes.RECOMMEND, body, null);
    }

    /**
     * What visitors like this one went on to do (POST /v1/lookalike, docs/lookalikes.md): aggregates over
     * at least 50 similar past visitors, never ids. {@code context} is the first request and session
     * (referrer, utm, userAgent, landingUrl, localHour, events); {@code options} may hold subject, consent,
     * scope, outcomes and explain. Null values are dropped and nothing is attached for you.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> lookalike(Map<String, Object> context, Map<String, Object> options) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (options != null) body.putAll(options);
        body.put("context", context);
        body.values().removeIf(java.util.Objects::isNull);
        return (Map<String, Object>) send("POST", Routes.LOOKALIKE, body, null);
    }

    /** {@link #lookalike(Map, Map)} for an anonymous visitor with only a context. */
    public Map<String, Object> lookalike(Map<String, Object> context) throws IOException {
        return lookalike(context, null);
    }

    /** Similarity to a seed (segment, audience, list, best_customers); options: subject or context. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> lookalikeScore(String seed, Map<String, Object> options) throws IOException {
        if (empty(seed)) throw new IllegalArgumentException("lookalikeScore: seed is required");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("seed", seed);
        if (options != null) body.putAll(options);
        body.values().removeIf(java.util.Objects::isNull);
        return (Map<String, Object>) send("POST", Routes.LOOKALIKE_SCORE, body, null);
    }

    // ---- Management API (EV-10, REC-3): the host the token URL points at, like the py SDK.

    String mgmt(String path, Map<String, String> q) {
        StringBuilder u = new StringBuilder(tokenUrl.split("/api/oauth/token", 2)[0].replaceAll("/+$", ""))
                .append("/api/v1").append(path);
        char sep = '?';
        if (!empty(org) && (q == null || !q.containsKey("orgId"))) { u.append("?orgId=").append(enc(org)); sep = '&'; } // orgId first, like the py SDK
        // environment selects the data space (prod is the default and is not sent); a per-call value wins.
        if (!empty(environment) && !"prod".equals(environment) && (q == null || !q.containsKey("environment"))) {
            u.append(sep).append("environment=").append(enc(environment));
            sep = '&';
        }
        if (q != null) for (Map.Entry<String, String> e : q.entrySet()) {
            if (empty(e.getValue())) continue;
            u.append(sep).append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            sep = '&';
        }
        return u.toString();
    }

    /**
     * Every item of a management list (GET {@code path}, e.g. "/audiences"), fetched page by page as the
     * stream is consumed. {@code query} (sort, limit, search, filter[f]) is copied, never changed; the
     * cursor follows nextCursor until it is null. An HTTP failure surfaces as UncheckedIOException.
     */
    @SuppressWarnings("unchecked")
    public java.util.stream.Stream<Map<String, Object>> paginate(String path, Map<String, String> query) {
        Map<String, String> q = new LinkedHashMap<>(query == null ? Map.of() : query);
        java.util.Iterator<Map<String, Object>> it = new java.util.Iterator<>() {
            java.util.Iterator<Object> page = Collections.emptyIterator();
            boolean done;

            public boolean hasNext() {
                while (!page.hasNext() && !done) {
                    Map<String, Object> r;
                    try {
                        r = (Map<String, Object>) send("GET", mgmt(path, q), null, null);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                    if (r == null) r = Map.of();
                    Object items = null;
                    for (String k : List.of("items", "rows", "members", "nodes", "profiles")) if (items == null) items = r.get(k);
                    page = items instanceof List ? ((List<Object>) items).iterator() : Collections.emptyIterator();
                    Object next = r.get("nextCursor") != null ? r.get("nextCursor") : r.get("next"); // profile export answers `next`
                    if (next instanceof String && !((String) next).isEmpty()) q.put("cursor", (String) next);
                    else done = true;
                }
                return page.hasNext();
            }

            public Map<String, Object> next() {
                if (!hasNext()) throw new java.util.NoSuchElementException();
                return (Map<String, Object>) page.next();
            }
        };
        return java.util.stream.StreamSupport.stream(
                java.util.Spliterators.spliteratorUnknownSize(it, java.util.Spliterator.ORDERED), false);
    }

    /** The aspect catalogue: the standard vocabulary plus your org's overrides. */
    public Aspects aspects() { return new Aspects(); }

    public final class Aspects {
        private Aspects() {}

        /** One page: {items, total, nextCursor}. Query keys: search, domain, sensitivity, cursor, limit. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> list(Map<String, String> query) throws IOException {
            return (Map<String, Object>) send("GET", mgmt("/aspects", query), null, null);
        }

        /** Every aspect matching the query, paged lazily. */
        public java.util.stream.Stream<Map<String, Object>> all(Map<String, String> query) {
            return paginate("/aspects", query);
        }

        /** One aspect with relations and graph; depth 1 or 2, null for the server default. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> get(String key, Integer depth) throws IOException {
            return (Map<String, Object>) send("GET", mgmt("/aspects/" + enc(key),
                    depth == null ? null : Map.of("depth", depth.toString())), null, null);
        }

        /** {@link #get(String, Integer)} narrowed to relation kinds ({@code types}, comma-separated) and edge weight. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> get(String key, Integer depth, String types, Double minWeight) throws IOException {
            Map<String, String> q = new LinkedHashMap<>();
            if (depth != null) q.put("depth", depth.toString());
            if (types != null) q.put("types", types);
            if (minWeight != null) q.put("minWeight", minWeight.toString());
            return (Map<String, Object>) send("GET", mgmt("/aspects/" + enc(key), q), null, null);
        }

        @SuppressWarnings("unchecked")
        public Map<String, Object> domains() throws IOException {
            return (Map<String, Object>) send("GET", mgmt("/aspects/domains", null), null, null);
        }

        /** {disabled?, label?, purposes?, explicitConsent?}; a null value resets that field. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> setOverride(String key, Map<String, Object> override) throws IOException {
            return (Map<String, Object>) send("PUT", mgmt("/aspects/" + enc(key) + "/override", null), override, null);
        }

        public void clearOverride(String key) throws IOException {
            send("DELETE", mgmt("/aspects/" + enc(key) + "/override", null), null, null);
        }
    }

    /** Management jobs: every long-running operation of the API reports its status here. */
    public Jobs jobs() { return new Jobs(); }

    public final class Jobs {
        private Jobs() {}

        /** One page, newest first: {items, total, nextCursor}. Query keys: kind, status, limit, cursor. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> list(Map<String, String> query) throws IOException {
            return (Map<String, Object>) send("GET", mgmt("/jobs", query), null, null);
        }

        @SuppressWarnings("unchecked")
        public Map<String, Object> get(String id) throws IOException {
            return (Map<String, Object>) send("GET", mgmt("/jobs/" + enc(id), null), null, null);
        }

        /** Cancels a queued or running job; 409 conflict when it has already ended. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> cancel(String id) throws IOException {
            return (Map<String, Object>) send("POST", mgmt("/jobs/" + enc(id) + "/cancel", null), null, null);
        }

        /**
         * Polls until the job has ended and returns it (succeeded, failed or cancelled: check
         * {@code status}). Throws code {@code job_wait_timeout} (status 0) after timeoutMs (default 5
         * minutes); the job keeps running. Null timeoutMs / intervalMs use the defaults.
         */
        public Map<String, Object> wait(String id, Long timeoutMs, Long intervalMs) throws IOException {
            long until = System.nanoTime() + (timeoutMs == null ? 300_000L : timeoutMs) * 1_000_000L;
            long every = intervalMs == null ? 2000L : intervalMs;
            for (;;) {
                Map<String, Object> job = get(id);
                Object st = job == null ? null : job.get("status");
                if (!"queued".equals(st) && !"running".equals(st)) return job;
                long left = (until - System.nanoTime()) / 1_000_000L;
                if (left <= 0) throw new BivrothaException(0, "", Map.of(), "job_wait_timeout");
                try {
                    Thread.sleep(Math.min(every, left));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("bivrotha: interrupted");
                }
            }
        }
    }

    /** GET /consent/tombstones: whether the subject is erased, and whether the tombstone is still active. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getTombstone(String subject) throws IOException {
        return (Map<String, Object>) send("GET", mgmt("/consent/tombstones", Map.of("subject", subject)), null, null);
    }

    /** DELETE /consent/tombstones: lifts the tombstone, with the reason kept in the audit trail. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> liftTombstone(String subject, String reason) throws IOException {
        return (Map<String, Object>) send("DELETE", mgmt("/consent/tombstones", Map.of("subject", subject)),
                Map.of("reason", reason), null);
    }

    // ---- the generated methods of AdminGen (sdk/go/gen/mgmt_ops.json) land here

    private static String qstr(Object v) {
        if (v instanceof Collection) return ((Collection<?>) v).stream().map(Bivrotha::qstr).collect(Collectors.joining(","));
        return String.valueOf(v);
    }

    /** ISO-8601 UTC with milliseconds; a string that does not parse is sent as it is. */
    private static Object isoMs(Object v) {
        try {
            return java.time.OffsetDateTime.parse(String.valueOf(v)).withOffsetSameInstant(ZoneOffset.UTC)
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"));
        } catch (java.time.format.DateTimeParseException e) {
            return v;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> adminParams(Map<String, Object> params, Map<String, Object> o) {
        Map<String, Object> p = new LinkedHashMap<>();
        if (o.get("defaults") != null) p.putAll((Map<String, Object>) o.get("defaults"));
        if (params != null) p.putAll(params);
        for (Object k : (List<Object>) o.getOrDefault("time", List.of())) if (p.get(k) != null) p.put((String) k, isoMs(p.get(k)));
        return p;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> adminQuery(Map<String, Object> p, Map<String, Object> o, boolean rest) {
        Map<String, String> q = new LinkedHashMap<>();
        if (o.get("fixed") != null) ((Map<String, Object>) o.get("fixed")).forEach((k, v) -> q.put(k, String.valueOf(v)));
        List<Object> only = (List<Object>) o.getOrDefault("query", List.of());
        Map<String, Object> rename = (Map<String, Object>) o.getOrDefault("rename", Map.of());
        p.forEach((k, v) -> {
            if (v != null && (!rest || only.contains(k))) q.put((String) rename.getOrDefault(k, k), qstr(v));
        });
        return q;
    }

    /**
     * One management call (plumbing of {@link AdminGen}): path ids fill the {@code {}} holes; {@code o.body} is
     * none (params are the query), rest (params outside {@code o.query} are the JSON body) or whole (params are the body).
     */
    @Override
    @SuppressWarnings("unchecked")
    public Object mgmtCall(String method, String path, String[] args, Map<String, Object> params, Map<String, Object> o) throws IOException {
        for (String a : args) path = path.replaceFirst("\\{\\}", Matcher.quoteReplacement(enc(a).replace("+", "%20")));
        Map<String, Object> p = adminParams(params, o);
        String mode = (String) o.get("body");
        Object body = null;
        if ("whole".equals(mode)) {
            body = p;
        } else if ("rest".equals(mode)) {
            Map<String, Object> b = new LinkedHashMap<>(p);
            b.keySet().removeAll((List<Object>) o.getOrDefault("query", List.of()));
            body = b;
        }
        boolean write = method.equals("POST") || method.equals("PUT") || method.equals("PATCH");
        return send(method, mgmt(path, adminQuery(p, o, !"none".equals(mode))), body, write ? uuid() : null);
    }

    /** Every item of a list, page by page (plumbing of {@link AdminGen}); the filters go with every page. */
    @Override
    public java.util.stream.Stream<Map<String, Object>> mgmtPager(String path, Map<String, Object> params, Map<String, Object> o) {
        return paginate(path, adminQuery(adminParams(params, o), o, false));
    }

    /**
     * The rows of a done bulk run, read from the NDJSON of its result link (no credential is sent to it).
     * Throws code {@code bulk_not_done} while the run has no link.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> recommendBulkDownload(String id) throws IOException {
        Map<String, Object> run = (Map<String, Object>) recommendBulkGet(id, null);
        if (run == null || !(run.get("resultUrl") instanceof String) || ((String) run.get("resultUrl")).isEmpty()) {
            throw new BivrothaException(409, Json.write(Map.of("error", "bulk_not_done", "message", "run " + id + " is " + (run == null ? "?" : run.get("status")))));
        }
        HttpResponse<String> res = exchange(HttpRequest.newBuilder(URI.create((String) run.get("resultUrl"))).timeout(Duration.ofSeconds(10)).GET().build());
        if (res.statusCode() >= 300) throw new BivrothaException(res.statusCode(), "bulk results: HTTP " + res.statusCode());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String l : res.body().split("\n")) if (!l.isBlank()) rows.add((Map<String, Object>) Json.parse(l));
        return rows;
    }

    /** GET /billing: plan, period, usage and devLookups {used, limit}. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> billing() throws IOException {
        return (Map<String, Object>) send("GET", mgmt("/billing", null), null, null);
    }

    /** POST /schemas/vocabulary: {vocabulary, events:[{eventName, status, error?}]}; merge adds missing optional fields. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> installVocabulary(String version, boolean merge) throws IOException {
        return installVocabulary(version, merge, null);
    }

    /** {@link #installVocabulary(String, boolean)} for one named pack (core, app_lifecycle, live_commerce, marketplace). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> installVocabulary(String version, boolean merge, String pack) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("version", empty(version) ? "v1" : version);
        if (merge) q.put("merge", "true");
        if (!empty(pack)) q.put("pack", pack);
        return (Map<String, Object>) send("POST", mgmt("/schemas/vocabulary", q), null, null);
    }

    /** DELETE /events by subject, event id or time range; dryRun counts without deleting. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> deleteEvents(String subject, String eventId, String from, String to,
                                            String eventName, boolean dryRun) throws IOException {
        if (empty(subject) && empty(eventId) && empty(from) && empty(to))
            throw new IllegalArgumentException("subject, eventId or a time range required");
        Map<String, String> q = new java.util.LinkedHashMap<>();
        q.put("subject", subject); q.put("eventId", eventId); q.put("from", from); q.put("to", to);
        q.put("eventName", eventName); q.put("propertyId", propertyId); q.put("dryRun", dryRun ? "true" : null);
        return (Map<String, Object>) send("DELETE", mgmt("/events", q), null, uuid());
    }

    /** POST /events/refunds: full refund when amount (a decimal string) is null. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> refund(String eventId, String reason, String amount, String currency) throws IOException {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("eventId", eventId); body.put("reason", reason);
        if (amount != null) body.put("amount", amount);
        if (currency != null) body.put("currency", currency);
        return (Map<String, Object>) send("POST", mgmt("/events/refunds", null), body, uuid());
    }

    /** GET /events/refunds, optionally for one purchase (eventId may be null). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> refunds(String eventId) throws IOException {
        return (Map<String, Object>) send("GET", mgmt("/events/refunds", Collections.singletonMap("eventId", eventId)), null, null);
    }

    /** PUT /catalogs/items in chunks of 1000. mode "replace" over more than one chunk uses a replace
     *  session: nothing is deleted until commit; a failed chunk aborts it. */
    public Map<String, Object> catalogUpsert(List<Map<String, Object>> items, String catalog, String mode) throws IOException {
        return catalogUpsert(items, catalog, mode, null);
    }

    /** catalogUpsert with the MK-44 effects: "profile_only" or "none" stores the items without letting their
     *  changes start journeys (a history load); "all" or null sends nothing. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> catalogUpsert(List<Map<String, Object>> items, String catalog, String mode, String effects) throws IOException {
        String cat = catalog == null ? "default" : catalog, m = mode == null ? "upsert" : mode;
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("upserted", 0);
        if (items.isEmpty()) return out;
        String url = mgmt("/catalogs/items", null);
        String rid = null;
        if (m.equals("replace") && items.size() > 1000)
            rid = (String) ((Map<String, Object>) send("POST", mgmt("/catalogs/items/replace", null), Map.of("catalog", cat), uuid())).get("replaceId");
        long upserted = 0;
        try {
            for (int i = 0; i < items.size(); i += 1000) {
                Map<String, Object> body = new java.util.LinkedHashMap<>();
                body.put("catalog", cat); body.put("mode", m); body.put("items", items.subList(i, Math.min(i + 1000, items.size())));
                if (rid != null) body.put("replaceId", rid);
                if ("profile_only".equals(effects) || "none".equals(effects)) body.put("effects", effects);
                Map<String, Object> r = (Map<String, Object>) send("PUT", url, body, uuid());
                if (r != null && r.get("upserted") instanceof Number) upserted += ((Number) r.get("upserted")).longValue();
                if (r != null && r.containsKey("deleted")) out.put("deleted", r.get("deleted"));
            }
            if (rid != null)
                out.put("deleted", ((Map<String, Object>) send("POST", mgmt("/catalogs/items/replace/commit", null),
                        Map.of("catalog", cat, "replaceId", rid), uuid())).get("deleted"));
        } catch (IOException | RuntimeException e) {
            if (rid != null) try { send("DELETE", mgmt("/catalogs/items/replace", Map.of("replaceId", rid)), null, null); } catch (IOException ignored) { }
            throw e;
        }
        out.put("upserted", upserted);
        return out;
    }

    /** POST /catalogs/items/import (RC-27): queues an import of the file; {@code options} (url, catalog, format,
     *  compression, mode, replaceId, maxRejects, effects) are posted as given. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> catalogImport(Map<String, Object> options) throws IOException {
        return (Map<String, Object>) send("POST", mgmt("/catalogs/items/import", null), options, uuid());
    }

    /** DELETE /catalogs/items by ids, in chunks of 1000. reason "sold" (MK-44) logs each delete as a sale, which
     *  starts the journeys whose entry is a sold change; the default "removed" starts none. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> catalogDelete(List<String> ids, String catalog, String reason) throws IOException {
        String cat = catalog == null ? "default" : catalog;
        long deleted = 0;
        for (int i = 0; i < ids.size(); i += 1000) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("catalog", cat);
            body.put("ids", ids.subList(i, Math.min(i + 1000, ids.size())));
            if ("sold".equals(reason)) body.put("reason", "sold");
            Map<String, Object> r = (Map<String, Object>) send("DELETE", mgmt("/catalogs/items", null), body, uuid());
            if (r != null && r.get("deleted") instanceof Number) deleted += ((Number) r.get("deleted")).longValue();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("catalog", cat);
        out.put("deleted", deleted);
        return out;
    }

    /** GET /catalogs/changes (MK-44): what the catalog log detected (created, price_dropped, back_in_stock, sold, ...),
     *  oldest first. Page with {@code after} (the last changeId read); nextAfter is set while more follow.
     *  Only the options given (null: not sent) are sent. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> catalogChanges(String catalog, String kind, Long after, Integer limit) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("catalog", catalog);
        q.put("kind", kind);
        q.put("after", after == null ? null : String.valueOf(after));
        q.put("limit", limit == null ? null : String.valueOf(limit));
        return (Map<String, Object>) send("GET", mgmt("/catalogs/changes", q), null, null);
    }

    private static Map<String, Object> ident(String kind, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("value", value);
        return m;
    }

    /** Builds the proto-JSON event.v1.Envelope. The subject carries the anonymous id and/or the account id; with neither it is empty. */
    private static Map<String, Object> envelope(String id, String name, Map<String, Object> props, Subject who,
                                                String purpose, List<Object> ids, String traceparent) {
        if (empty(purpose)) purpose = DEFAULT_PURPOSE;
        purpose = PURPOSES.getOrDefault(purpose, purpose);
        String account = who == null ? null : who.accountId;
        String anon = who == null ? null : who.anonymousId;
        Map<String, Object> subject = new LinkedHashMap<>();
        // The anonymous id only when there is one: with accountId alone the edge stores the event
        // under the account, and an event id must never stand in for a subject.
        if (!empty(anon)) subject.put("propertyIdScoped", anon);
        if (!empty(account)) subject.put("accountId", account);
        if (ids != null && !ids.isEmpty()) subject.put("identifiers", ids);

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("eventId", id);
        if (!empty(name)) env.put("eventName", name);
        env.put("schemaVersion", 1);
        env.put("occurredAt", ISO_MS.format(Instant.now()));
        env.put("subject", subject);
        env.put("purposes", List.of(purpose));
        env.put("attributes", props == null ? Map.of() : props); // always an object, like the other SDKs (EV-14 conformance)
        env.put("provenance", Map.of("sdk", SDK, "sdkVersion", VERSION));
        trace(env, traceparent);
        return env;
    }

    private synchronized String token() throws IOException {
        if (!empty(apiKey)) return apiKey;
        if (jwt != null && Instant.now().plusSeconds(30).isBefore(jwtExp)) return jwt;
        String form = "client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret) + "&grant_type=client_credentials";
        HttpRequest req = HttpRequest.newBuilder(URI.create(tokenUrl))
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
        return send(method, path, body, idem, 0);
    }

    /** extraMs: extra request time on top of the 10 s timeout, for a write that waits on the edge. */
    private Object send(String method, String path, Object body, String idem, int extraMs) throws IOException {
        String payload = body == null ? null : Json.write(body);
        for (int attempt = 0; ; attempt++) {
            boolean last = attempt >= maxRetries;
            long waitMs = 0;
            HttpResponse<String> res;
            try {
                res = once(method, path, payload, idem, extraMs);
            } catch (InterruptedIOException e) {
                throw e;
            } catch (BivrothaException e) {
                if (last || !e.retryable()) throw e;
                waitMs = e.retryAfter() * 1000;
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
                BivrothaException e = BivrothaException.of(status, res.body(), retryAfter(res));
                // erase_rate_limited is not retryable: its Retry-After can be most of an hour
                if (!e.retryable() || last) throw e;
                waitMs = e.retryAfter() * 1000;
            }
            sleep.accept(Math.max(waitMs, (long) (ThreadLocalRandom.current().nextDouble() * Math.min(5000, 100 * Math.pow(2, attempt)))));
        }
    }

    private static Integer retryAfter(HttpResponse<String> res) {
        try {
            return res.headers().firstValue("retry-after").map(v -> Integer.valueOf(v.trim())).orElse(null);
        } catch (NumberFormatException e) {
            return null; // an HTTP date: not a seconds count
        }
    }

    private HttpResponse<String> once(String method, String path, String payload, String idem, int extraMs) throws IOException {
        HttpRequest.Builder req = authorize(HttpRequest.newBuilder(URI.create(path.startsWith("http://") || path.startsWith("https://") ? path : baseUrl + path))
                .timeout(Duration.ofSeconds(10).plusMillis(extraMs)));
        if (payload != null) req.header("content-type", "application/json");
        if (idem != null) req.header("idempotency-key", idem);
        req.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        return exchange(req.build());
    }

    private HttpRequest.Builder authorize(HttpRequest.Builder req) throws IOException {
        if (propertyId != null) return req.header("x-bivrotha-property", propertyId).header("x-bivrotha-secret", apiKey);
        return req.header("authorization", "Bearer " + token());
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
