package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

@SuppressWarnings("unchecked")
class EnvelopesTest {
    private static Map<String, Object> env(String id) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", id);
        e.put("type", "acme.form.submitted");
        e.put("occurred_at", "2026-12-19T10:00:00Z");
        e.put("person", Map.of("id", "acc_1"));
        return e;
    }

    private static Map<String, Object> conformance() throws IOException {
        Path p = Path.of("testdata/conformance.json");
        if (!Files.exists(p)) p = Path.of("../conformance.json");
        return (Map<String, Object>) Json.parse(Files.readString(p));
    }

    /** A server answering every request with status and answer, recording body and signature. */
    private static HttpServer serve(int status, String answer, List<String[]> seen, AtomicInteger calls) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            calls.incrementAndGet();
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(new String[] {body, x.getRequestHeaders().getFirst(Webhooks.SIGNATURE_HEADER)});
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        s.start();
        return s;
    }

    private static String url(HttpServer s) { return "http://127.0.0.1:" + s.getAddress().getPort() + "/in"; }

    @Test
    void signatureVector() {
        assertEquals("t=1797681600,v1=095900d381a461377547baa42d781cd1cb42e75a4e1980084cde3013403cc53e",
                Webhooks.signWebhook("whsec_test", "{\"a\":1}", 1797681600L));
    }

    @Test
    void verifyChecksTheSecretToleranceAndRotatedSignatures() {
        String h = Webhooks.signWebhook("s", "{}", 1000);
        assertTrue(Webhooks.verifyWebhook("s", "{}", h, 0, 1000 + 300));
        assertFalse(Webhooks.verifyWebhook("s", "{}", h, 0, 1000 + 301));
        assertFalse(Webhooks.verifyWebhook("other", "{}", h, 0, 1000));
        assertFalse(Webhooks.verifyWebhook("s", "{ }", h, 0, 1000));
        assertFalse(Webhooks.verifyWebhook("s", "{}", null, 0, 1000));
        assertTrue(Webhooks.verifyWebhook("s", "{}", Webhooks.signWebhook("old", "{}", 1000) + ",v1="
                + Webhooks.signWebhook("s", "{}", 1000).split(",v1=")[1], 0, 1000));
    }

    @TestFactory
    List<DynamicTest> webhookRotationVectors() throws IOException {
        List<DynamicTest> out = new ArrayList<>();
        for (Object o : (List<Object>) ((Map<String, Object>) conformance().get("webhookRotation")).get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            out.add(DynamicTest.dynamicTest((String) c.get("name"), () -> assertEquals(c.get("expect"),
                    Webhooks.verifyWebhook((String) c.get("secret"), (String) c.get("body"), (String) c.get("header"), 0, ((Number) c.get("now")).longValue()))));
        }
        assertFalse(out.isEmpty());
        return out;
    }

    @TestFactory
    List<DynamicTest> sharedWebhookVectors() throws IOException {
        List<DynamicTest> out = new ArrayList<>();
        for (Object o : (List<Object>) ((Map<String, Object>) conformance().get("webhooks")).get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            if (!"v1".equals(c.get("signature")) || Boolean.TRUE.equals(c.get("bare"))) continue;
            long now = ((Number) c.get("now")).longValue();
            long skew = c.get("skew") == null ? 0 : ((Number) c.get("skew")).longValue();
            String body = (String) c.get("body");
            Map<String, Object> expect = (Map<String, Object>) c.get("expect");
            boolean valid = !"webhook_signature_invalid".equals(expect.get("error"));
            out.add(DynamicTest.dynamicTest((String) c.get("name"), () -> assertEquals(valid,
                    Webhooks.verifyWebhook("whsec_test", Boolean.TRUE.equals(c.get("tamper")) ? body + " " : body, Webhooks.signWebhook((String) c.get("secret"), body, now + skew), 0, now))));
        }
        assertFalse(out.isEmpty());
        return out;
    }

    @Test
    void signsTheRawBodyAndReturnsThePerItemResults() throws Exception {
        List<String[]> seen = new ArrayList<>();
        HttpServer s = serve(202, "{\"accepted\":1,\"results\":[{\"id\":\"a\",\"status\":\"accepted\",\"events\":1},{\"id\":\"b\",\"status\":\"ignored\",\"events\":0}]}", seen, new AtomicInteger());
        try {
            List<Map<String, Object>> r = Envelopes.sendEnvelopes(null, url(s), "whsec", List.of(env("a"), env("b")), 1766138400L);
            assertEquals("accepted", r.get(0).get("status"));
            assertEquals("ignored", r.get(1).get("status"));
            assertTrue(((List<Object>) Json.parse(seen.get(0)[0])).size() == 2);
            assertTrue(Webhooks.verifyWebhook("whsec", seen.get(0)[0], seen.get(0)[1], 0, 1766138400L));
        } finally {
            s.stop(0);
        }
    }

    @Test
    void oneEnvelopeIsPostedAsAnObject() throws Exception {
        List<String[]> seen = new ArrayList<>();
        HttpServer s = serve(202, "{\"accepted\":1}", seen, new AtomicInteger());
        try {
            Envelopes.sendEnvelopes(url(s), "s", List.of(env("a")));
            assertEquals("a", ((Map<String, Object>) Json.parse(seen.get(0)[0])).get("id"));
        } finally {
            s.stop(0);
        }
    }

    @Test
    void refusesAnEmptyOrOversizedBatchWithoutARequest() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer s = serve(202, "{}", new ArrayList<>(), calls);
        try {
            List<Map<String, Object>> big = new ArrayList<>();
            for (int i = 0; i <= Envelopes.MAX_ENVELOPE_BATCH; i++) big.add(env("e" + i));
            for (List<Map<String, Object>> batch : List.of(List.<Map<String, Object>>of(), big)) {
                BivrothaException e = assertThrows(BivrothaException.class, () -> Envelopes.sendEnvelopes(url(s), "s", batch));
                assertEquals("too_many", e.code());
            }
            assertEquals(0, calls.get());
        } finally {
            s.stop(0);
        }
    }

    @TestFactory
    List<DynamicTest> signedEnvelopeBatchConformance() throws IOException {
        List<DynamicTest> out = new ArrayList<>();
        Map<String, Object> section = (Map<String, Object>) conformance().get("signedEnvelopeBatch");
        for (Object o : (List<Object>) section.get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            out.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                AtomicInteger calls = new AtomicInteger();
                int status = c.get("status") == null ? 202 : ((Number) c.get("status")).intValue();
                HttpServer s = serve(status, Json.write(c.getOrDefault("answer", Map.of())), new ArrayList<>(), calls);
                try {
                    List<Map<String, Object>> sent = new ArrayList<>();
                    for (int i = 0; i < ((Number) c.get("envelopes")).intValue(); i++) sent.add(env("e" + (i + 1)));
                    if (c.get("error") != null) {
                        BivrothaException e = assertThrows(BivrothaException.class, () -> Envelopes.sendEnvelopes(url(s), "s", sent));
                        assertEquals(c.get("error"), e.code());
                    } else {
                        assertEquals(c.get("returns"), Envelopes.sendEnvelopes(url(s), "s", sent));
                    }
                    if (c.containsKey("request") && c.get("request") == null) assertEquals(0, calls.get());
                } finally {
                    s.stop(0);
                }
            }));
        }
        assertFalse(out.isEmpty());
        return out;
    }

    private static String legacySha256(String secret, String body) throws Exception {
        javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
        m.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        StringBuilder sb = new StringBuilder("sha256=");
        for (byte b : m.doFinal(body.getBytes(java.nio.charset.StandardCharsets.UTF_8))) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    @TestFactory
    List<DynamicTest> constructEventRunsEverySharedWebhookCase() throws IOException {
        List<DynamicTest> out = new ArrayList<>();
        for (Object o : (List<Object>) ((Map<String, Object>) conformance().get("webhooks")).get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            out.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                String secret = (String) c.get("secret"), body = (String) c.get("body");
                long now = ((Number) c.get("now")).longValue();
                long t = now + (c.get("skew") == null ? 0 : ((Number) c.get("skew")).longValue());
                String sig;
                switch ((String) c.get("signature")) {
                    case "v1": sig = Webhooks.signWebhook(secret, body, t); break;
                    case "v1_overlap": sig = Webhooks.signWebhook("another", body, t) + ",v1=" + Webhooks.signWebhook(secret, body, t).split(",v1=")[1]; break;
                    case "bad": sig = Webhooks.signWebhook("another", body, t); break;
                    case "sha256": sig = legacySha256(secret, body); break;
                    default: sig = null;
                }
                boolean bare = Boolean.TRUE.equals(c.get("bare"));
                Map<String, String> headers = new java.util.HashMap<>();
                if (!bare) for (Map.Entry<String, Object> e : ((Map<String, Object>) c.get("headers")).entrySet()) headers.put(e.getKey(), (String) e.getValue());
                String seen = Boolean.TRUE.equals(c.get("tamper")) ? body + " " : body;
                Map<String, Object> expect = (Map<String, Object>) c.get("expect");
                boolean strict = Boolean.TRUE.equals(c.get("strict"));
                if (expect.get("error") != null) {
                    BivrothaException e = assertThrows(BivrothaException.class, () -> Webhooks.constructEvent(secret, seen, headers, sig, bare ? (String) c.get("event") : null, null, strict, 0, now));
                    assertEquals(expect.get("error"), e.code());
                } else {
                    Webhooks.WebhookEvent ev = Webhooks.constructEvent(secret, seen, headers, sig, bare ? (String) c.get("event") : null, null, strict, 0, now);
                    assertEquals(expect.get("type"), ev.type);
                    assertEquals(expect.get("family"), ev.family);
                    assertEquals(expect.get("deliveryId"), ev.deliveryId);
                }
            }));
        }
        assertTrue(out.size() >= 17);
        return out;
    }
}
