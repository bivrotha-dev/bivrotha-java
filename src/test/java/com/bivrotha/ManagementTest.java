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
        for (String section : List.of("management", "jobs", "catalog")) {
            Map<String, Object> f = (Map<String, Object>) all.get(section);
            for (Object o : (List<Object>) f.get("cases")) {
                Map<String, Object> c = (Map<String, Object>) o;
                // catalog: only the MK-44 cases (changes, effects); the rest of the section is node-only so far
                if ("catalog".equals(section) && !CATALOG_CASES.matcher((String) c.get("name")).find()) continue;
                tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> run(c)));
            }
        }
        return tests;
    }

    static final java.util.regex.Pattern CATALOG_CASES = java.util.regex.Pattern.compile("^(changes |upsert sends effects|upsert leaves effects|import posts effects)");

    private static Map<String, String> strs(Map<String, Object> call, String... keys) {
        Map<String, String> q = new LinkedHashMap<>();
        for (String k : keys) if (call.get(k) != null) q.put(k, String.valueOf(call.get(k)));
        return q;
    }

    private static Map<String, Object> without(Map<String, Object> m, String key) {
        Map<String, Object> o = new LinkedHashMap<>(m);
        o.remove(key);
        return o;
    }

    /** Every field of want is in got (extra response fields are fine). */
    static boolean within(Object want, Object got) {
        if (want instanceof Map) {
            if (!(got instanceof Map)) return false;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) want).entrySet())
                if (!within(e.getValue(), ((Map<String, Object>) got).get(e.getKey()))) return false;
            return true;
        }
        if (want instanceof List) {
            List<Object> w = (List<Object>) want;
            if (!(got instanceof List) || ((List<Object>) got).size() != w.size()) return false;
            for (int i = 0; i < w.size(); i++) if (!within(w.get(i), ((List<Object>) got).get(i))) return false;
            return true;
        }
        return java.util.Objects.equals(want, got);
    }

    static void run(Map<String, Object> c) throws Throwable {
        List<Object> exchanges = (List<Object>) c.get("exchanges");
        List<Object> got = Collections.synchronizedList(new ArrayList<>());
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("method", ex.getRequestMethod());
            s.put("path", ex.getRequestURI().getRawPath());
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
            // result links name the platform host; the fake serves them too
            boolean isDownload = "recommend.bulk.download".equals(((Map<String, Object>) c.get("call")).get("op"));
            String self = "http://127.0.0.1:" + srv.getAddress().getPort();
            byte[] resp = x.get("response") == null ? new byte[0] : Json.write(x.get("response")).replace(isDownload ? "https://app/" : "\0", self + "/").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, resp.length == 0 ? -1 : resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        srv.start();
        try {
            String host = "http://127.0.0.1:" + srv.getAddress().getPort();
            // apiKey skips the OAuth exchange; the token URL only names the app host.
            Map<String, Object> call = (Map<String, Object>) c.get("call");
            Bivrotha.Builder builder = Bivrotha.builder().baseUrl(host).tokenUrl(host + "/api/oauth/token").apiKey("k").sleep(ms -> {});
            // OP-12: a case may build the client with the data-space environment, sent next to the org
            if (call.get("adminEnvironment") != null) builder.environment((String) call.get("adminEnvironment")).org((String) call.get("orgId"));
            Bivrotha cl = builder.build();
            String key = (String) call.get("key");
            ThrowingSupplier<Object> op = () -> {
                switch ((String) call.get("op")) {
                    case "aspects.list": return cl.aspects().list(strs(call, "search", "domain", "sensitivity", "limit", "cursor", "type", "origin"));
                    case "aspects.all": return cl.aspects().all(strs(call, "search", "domain", "sensitivity", "limit")).collect(Collectors.toList());
                    case "aspects.get": return cl.aspects().get(key, call.get("depth") == null ? null : ((Number) call.get("depth")).intValue(),
                            (String) call.get("types"), call.get("minWeight") == null ? null : ((Number) call.get("minWeight")).doubleValue());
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
                        return cl.installVocabulary((String) call.get("version"), Boolean.TRUE.equals(call.get("merge")), (String) call.get("pack"));
                    case "members.tokens": { // list, then end one token when the case names it
                        Object out = cl.membersTokens((String) call.get("userId"), Map.of("orgId", call.get("orgId")));
                        return call.get("revoke") == null ? out
                                : cl.membersRevokeToken((String) call.get("userId"), (String) call.get("revoke"), Map.of("orgId", call.get("orgId")));
                    }
                    case "recommend.bulk.download": return cl.recommendBulkDownload((String) call.get("id"));
                    case "tombstone.get": return cl.getTombstone((String) call.get("subject"));
                    case "tombstone.lift": return cl.liftTombstone((String) call.get("subject"), (String) call.get("reason"));
                    case "catalog.upsert": return cl.catalogUpsert((List<Map<String, Object>>) call.get("items"),
                            (String) call.get("catalog"), (String) call.get("mode"), (String) call.get("effects"));
                    case "catalog.import": return cl.catalogImport(without(call, "op"));
                    case "catalog.delete": return cl.catalogDelete((List<String>) call.get("ids"), (String) call.get("catalog"), (String) call.get("reason"));
                    case "catalog.changes": return cl.catalogChanges((String) call.get("catalog"), (String) call.get("kind"),
                            call.get("after") == null ? null : ((Number) call.get("after")).longValue(),
                            call.get("limit") == null ? null : ((Number) call.get("limit")).intValue());
                    case "jobs.list": return cl.jobs().list(strs(call, "kind", "status", "limit", "cursor"));
                    case "jobs.get": return cl.jobs().get((String) call.get("id"));
                    case "jobs.cancel": return cl.jobs().cancel((String) call.get("id"));
                    case "jobs.wait": return cl.jobs().wait((String) call.get("id"),
                            call.get("timeoutMs") == null ? null : ((Number) call.get("timeoutMs")).longValue(),
                            call.get("intervalMs") == null ? null : ((Number) call.get("intervalMs")).longValue());
                    default:
                        if (!MgmtOps.OPS.contains(call.get("op"))) throw new AssertionError("no Java client method for op " + call.get("op")); // fail, never skip
                        return MgmtOps.call(cl, call);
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
                Object res = op.get();
                org.junit.jupiter.api.Assertions.assertTrue(within(c.get("result"), res), "result " + Json.write(res) + ", want " + Json.write(c.get("result")));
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
