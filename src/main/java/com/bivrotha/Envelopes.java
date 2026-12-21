package com.bivrotha;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sending signed envelopes to a connector source (the {@code ingestUrl} of {@code POST /integrations}). */
public final class Envelopes {
    private Envelopes() {}

    /** The most envelopes one request carries (the edge answers 400 too_many past it). */
    public static final int MAX_ENVELOPE_BATCH = 100;

    private static final HttpClient DEFAULT = HttpClient.newHttpClient();

    /** As {@link #sendEnvelopes(HttpClient, String, String, List, Long)} with the default client and the current time. */
    public static List<Map<String, Object>> sendEnvelopes(String ingestUrl, String secret, List<? extends Map<String, ?>> envelopes)
            throws IOException, InterruptedException {
        return sendEnvelopes(null, ingestUrl, secret, envelopes, null);
    }

    /**
     * Sends 1 to {@link #MAX_ENVELOPE_BATCH} envelopes in one request (one is posted as an object, more
     * as an array), signed with the source's {@code secret}. A batch is not atomic: read the per-item
     * results, one per envelope in request order. A single envelope that the consent lane did not keep
     * comes back with {@code lane: "anonymous"}. A refused request (401, 400 too_many) throws a
     * {@link BivrothaException}; an empty or oversized batch is refused without a request. A null
     * {@code client} is a default one and a null {@code nowSeconds} is the current time.
     */
    public static List<Map<String, Object>> sendEnvelopes(HttpClient client, String ingestUrl, String secret,
            List<? extends Map<String, ?>> envelopes, Long nowSeconds) throws IOException, InterruptedException {
        if (envelopes == null || envelopes.isEmpty() || envelopes.size() > MAX_ENVELOPE_BATCH) {
            int n = envelopes == null ? 0 : envelopes.size();
            throw new BivrothaException(400, "{\"error\":\"too_many\",\"message\":\"a batch holds 1 to " + MAX_ENVELOPE_BATCH
                    + " envelopes, got " + n + "\"}");
        }
        String body = Json.write(envelopes.size() == 1 ? envelopes.get(0) : envelopes);
        long t = nowSeconds == null ? System.currentTimeMillis() / 1000 : nowSeconds;
        HttpRequest req = HttpRequest.newBuilder(URI.create(ingestUrl))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header(Webhooks.SIGNATURE_HEADER, Webhooks.signWebhook(secret, body, t))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res = (client == null ? DEFAULT : client).send(req, HttpResponse.BodyHandlers.ofString());
        int status = res.statusCode();
        String text = res.body() == null ? "" : res.body();
        if (status < 200 || status > 299) throw BivrothaException.of(status, text);
        Map<?, ?> answer = BivrothaException.parseObject(text); // an unreadable 2xx body is an answer with nothing in it
        if (answer.get("results") instanceof List) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : (List<?>) answer.get("results")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) o;
                out.add(m);
            }
            return out;
        }
        Map<String, Object> one = new LinkedHashMap<>();
        one.put("id", envelopes.get(0).get("id"));
        one.put("status", "accepted");
        one.put("events", answer.get("accepted") instanceof Number ? ((Number) answer.get("accepted")).longValue() : 0L);
        if (answer.get("warnings") instanceof List && !((List<?>) answer.get("warnings")).isEmpty()
                && ((List<?>) answer.get("warnings")).get(0) instanceof Map) {
            one.put("lane", "anonymous");
            one.put("reason", ((Map<?, ?>) ((List<?>) answer.get("warnings")).get(0)).get("code"));
        }
        return List.of(one);
    }
}
