package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.ThrowingSupplier;

/** The management section of sdk/conformance.json against a recording app host. */
@SuppressWarnings("unchecked")
class ManagementTest {
    @org.junit.jupiter.api.Test
    void mgmtSendsOrgFirst() {
        Bivrotha c = Bivrotha.builder().apiKey("k").tokenUrl("https://m.invalid/api/oauth/token").org("o1").build();
        assertEquals("https://m.invalid/api/v1/catalogs/items/replace?orgId=o1&replaceId=r",
                c.mgmt("/catalogs/items/replace", Map.of("replaceId", "r")));
    }

    @org.junit.jupiter.api.Test
    void jobsWaitTimesOutWhileTheJobIsStillRunning() throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            byte[] b = "{\"id\":\"j1\",\"kind\":\"events.import\",\"status\":\"running\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        srv.start();
        try {
            String host = "http://127.0.0.1:" + srv.getAddress().getPort();
            Bivrotha cl = Bivrotha.builder().baseUrl(host).tokenUrl(host + "/api/oauth/token").apiKey("k").build();
            BivrothaException e = assertThrows(BivrothaException.class, () -> cl.jobs().wait("j1", 20L, 1L));
            assertEquals("job_wait_timeout", e.code());
            assertEquals(0, e.status());
        } finally {
            srv.stop(0);
        }
    }

    @TestFactory
    List<DynamicTest> conformance() throws Exception {
        Path p = Path.of("testdata/conformance.json");
        if (!Files.exists(p)) p = Path.of("../conformance.json");
        Map<String, Object> all = (Map<String, Object>) Json.parse(Files.readString(p));
        List<DynamicTest> tests = new ArrayList<>();
        for (String section : List.of("management", "jobs")) {
            Map<String, Object> f = (Map<String, Object>) all.get(section);
            for (Object o : (List<Object>) f.get("cases")) {
                Map<String, Object> c = (Map<String, Object>) o;
                tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> run(c)));
            }
        }
        return tests;
    }

    private static Map<String, String> strs(Map<String, Object> call, String... keys) {
        Map<String, String> q = new LinkedHashMap<>();
        for (String k : keys) if (call.get(k) != null) q.put(k, String.valueOf(call.get(k)));
        return q;
    }

    static void run(Map<String, Object> c) throws Throwable {
        List<Object> exchanges = (List<Object>) c.get("exchanges");
        List<Object> got = Collections.synchronizedList(new ArrayList<>());
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("method", ex.getRequestMethod());
            s.put("path", ex.getRequestURI().getPath());
            Map<String, Object> q = new LinkedHashMap<>();
            String raw = ex.getRequestURI().getRawQuery();
            if (raw != null) for (String kv : raw.split("&")) {
                String[] p = kv.split("=", 2);
                q.put(URLDecoder.decode(p[0], StandardCharsets.UTF_8), URLDecoder.decode(p.length > 1 ? p[1] : "", StandardCharsets.UTF_8));
            }
            s.put("query", q);
            String b = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!b.isEmpty()) s.put("body", Json.parse(b));
            Map<String, Object> x = (Map<String, Object>) exchanges.get(Math.min(got.size(), exchanges.size() - 1));
            got.add(s);
            int status = ((Number) x.get("status")).intValue();
            byte[] resp = x.get("response") == null ? new byte[0] : Json.write(x.get("response")).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, resp.length == 0 ? -1 : resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        srv.start();
        try {
            String host = "http://127.0.0.1:" + srv.getAddress().getPort();
            // apiKey skips the OAuth exchange; the token URL only names the app host.
            Bivrotha cl = Bivrotha.builder().baseUrl(host).tokenUrl(host + "/api/oauth/token").apiKey("k").sleep(ms -> {}).build();
            Map<String, Object> call = (Map<String, Object>) c.get("call");
            String key = (String) call.get("key");
            ThrowingSupplier<Object> op = () -> {
                switch ((String) call.get("op")) {
                    case "aspects.list": return cl.aspects().list(strs(call, "search", "domain", "sensitivity", "limit", "cursor"));
                    case "aspects.all": return cl.aspects().all(strs(call, "search", "domain", "sensitivity", "limit")).collect(Collectors.toList());
                    case "aspects.get": return cl.aspects().get(key, call.get("depth") == null ? null : ((Number) call.get("depth")).intValue());
                    case "aspects.setOverride": return cl.aspects().setOverride(key, (Map<String, Object>) call.get("override"));
                    case "aspects.clearOverride": cl.aspects().clearOverride(key); return null;
                    case "paginate": {
                        Map<String, String> q = new LinkedHashMap<>();
                        ((Map<String, Object>) call.get("query")).forEach((k, v) -> q.put(k, String.valueOf(v)));
                        Map<String, String> before = new LinkedHashMap<>(q);
                        Object out = cl.paginate((String) call.get("path"), q).collect(Collectors.toList());
                        assertEquals(before, q, "caller's query mutated");
                        return out;
                    }
                    case "billing": return cl.billing();
                    case "vocabulary.install":
                        return cl.installVocabulary((String) call.get("version"), Boolean.TRUE.equals(call.get("merge")));
                    case "tombstone.get": return cl.getTombstone((String) call.get("subject"));
                    case "tombstone.lift": return cl.liftTombstone((String) call.get("subject"), (String) call.get("reason"));
                    case "jobs.list": return cl.jobs().list(strs(call, "kind", "status", "limit", "cursor"));
                    case "jobs.get": return cl.jobs().get((String) call.get("id"));
                    case "jobs.cancel": return cl.jobs().cancel((String) call.get("id"));
                    case "jobs.wait": return cl.jobs().wait((String) call.get("id"),
                            call.get("timeoutMs") == null ? null : ((Number) call.get("timeoutMs")).longValue(),
                            call.get("intervalMs") == null ? null : ((Number) call.get("intervalMs")).longValue());
                    default: throw new IllegalArgumentException("unknown op " + call.get("op"));
                }
            };
            if (c.get("error") != null) {
                Map<String, Object> want = (Map<String, Object>) c.get("error");
                BivrothaException e = assertThrows(BivrothaException.class, op::get);
                assertEquals(((Number) want.get("status")).intValue(), e.status());
                assertEquals(want.get("code"), e.code());
                if (want.containsKey("requiredPlan")) {
                    PlanUpgradeRequiredException pe = (PlanUpgradeRequiredException) e;
                    assertEquals(want.get("requiredPlan"), pe.requiredPlan());
                    assertEquals(want.get("feature"), pe.feature());
                }
                if ("invalid_cursor".equals(want.get("code"))) assertEquals(InvalidCursorException.class, e.getClass());
            } else {
                assertEquals(c.get("result"), op.get());
            }
            List<Object> wantReqs = new ArrayList<>();
            for (Object x : exchanges) {
                Map<String, Object> r = new LinkedHashMap<>((Map<String, Object>) ((Map<String, Object>) x).get("request"));
                r.putIfAbsent("query", Map.of());
                wantReqs.add(r);
            }
            assertEquals(wantReqs, got);
        } finally {
            srv.stop(0);
        }
    }
}
