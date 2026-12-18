package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class FlagsTest {
    @SuppressWarnings("unchecked")
    static Map<String, Object> vectors() throws Exception {
        Path p = Path.of("testdata/flags-v2-vectors.json");
        return (Map<String, Object>) Json.parse(Files.readString(Files.exists(p) ? p : Path.of("../flags-v2-vectors.json")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sharedV2Vectors() throws Exception {
        Map<String, Object> v = vectors();
        for (Object o : (List<Object>) v.get("bucket")) {
            Map<String, Object> b = (Map<String, Object>) o;
            double got = Flags.bucket((String) b.get("salt"), (String) b.get("flag"), (String) b.get("subject"));
            assertEquals(b.get("value"), String.format(java.util.Locale.ROOT, "%.12f", got));
        }
        Map<String, Map<String, Object>> flags = new java.util.HashMap<>();
        for (Object f : (List<Object>) v.get("flags")) flags.put((String) ((Map<String, Object>) f).get("key"), (Map<String, Object>) f);
        for (Object o : (List<Object>) v.get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            Flags.Decision d = Flags.evaluate(flags.get(c.get("flag")), (Map<String, Object>) c.get("ctx"));
            assertEquals(c.get("expect"), d.toMap(), (String) c.get("name"));
        }
        assertEquals(1_797_501_600_000L, Flags.parseRfc3339Ms("2026-12-17T10:00:00Z"));
        assertNull(Flags.parseRfc3339Ms("2026-13-01T00:00:00Z"));
    }

    @Test
    void clientFlagsRevokeOfflineAndTokenUrl() throws Exception {
        String doc = Json.write(Map.of("environment", "prod", "flags", vectors().get("flags")));
        List<String> paths = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean up = new AtomicBoolean(true);
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            paths.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            ex.getRequestBody().readAllBytes();
            String path = ex.getRequestURI().getPath();
            String body = path.equals("/v1/flags") ? doc
                    : path.equals("/api/oauth/token") ? "{\"access_token\":\"jwt\",\"expires_in\":3600}"
                    : "{\"revoked\":[\"collection_stopped\"]}";
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(up.get() ? 200 : 503, b.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        });
        srv.start();
        String base = "http://127.0.0.1:" + srv.getAddress().getPort();
        Path dir = Files.createTempDirectory("bvr");
        try {
            Bivrotha c = Bivrotha.builder().baseUrl(base).clientCredentials("i", "s")
                    .tokenUrl(base + "/api/oauth/token").offlineDir(dir).maxRetries(0).sleep(ms -> {}).build();
            assertEquals("control", c.flag("checkout", "acct-42"));
            assertTrue(paths.isEmpty());
            c.setConsent("analytics", "personalization");
            String v = c.flag("checkout", "acct-42");
            for (int i = 0; i < 20; i++) assertEquals(v, c.flag("checkout", "acct-42"));
            assertEquals(1, paths.stream().filter(p -> p.equals("GET /v1/flags")).count());
            assertEquals(1, paths.stream().filter(p -> p.equals("POST /v1/events")).count());
            assertEquals("POST /api/oauth/token", paths.get(0));
            up.set(false);
            assertTrue(c.track(new Bivrotha.Event("a")));
            assertEquals(1, Files.readAllLines(dir.resolve("bivrotha-outbox.jsonl")).size());
            up.set(true);
            c.track(new Bivrotha.Event("b"));
            assertEquals(0, c.flushOffline());
            Map<String, Object> out = c.revoke("u1", List.of("analytics"), true);
            assertEquals(List.of("collection_stopped"), out.get("revoked"));
        } finally {
            srv.stop(0);
        }
    }
}
