package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** eventIdFrom, trace context, aliasBatch, wait=processed, batch defaults and replay receipts (shared vectors + focused). */
@SuppressWarnings("unchecked")
class ParityTest {
    private static final String TP = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    private static ConformanceTest.FakeEdge edge(int status, Object body) throws IOException {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("status", status);
        r.put("body", body);
        return new ConformanceTest.FakeEdge(List.of(r));
    }

    @TestFactory
    List<DynamicTest> eventIdFromVectors() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) ConformanceTest.section("eventIdFrom").get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                String[] parts = ((List<Object>) c.get("parts")).toArray(new String[0]);
                assertEquals(c.get("expected"), Bivrotha.eventIdFrom((String) c.get("namespace"), parts));
            }));
        }
        return tests;
    }

    @Test
    void eventIdFromNeedsNamespace() {
        assertThrows(IllegalArgumentException.class, () -> Bivrotha.eventIdFrom(""));
    }

    @TestFactory
    List<DynamicTest> traceVectors() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) ConformanceTest.section("trace").get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            List<Object> sdks = (List<Object>) c.get("sdks");
            if (sdks != null && !sdks.contains("java")) continue;
            tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                ConformanceTest.FakeEdge e = edge(200, Map.of());
                try {
                    Bivrotha cl = e.client();
                    cl.setConsent("analytics");
                    Bivrotha.Event ev = new Bivrotha.Event("x", null, Bivrotha.Subject.account("u"), "analytics",
                            (String) c.get("traceparent"));
                    String header = (String) c.get("requestHeader");
                    if (header == null) {
                        cl.track(ev);
                    } else {
                        try (Bivrotha.Scope s = Bivrotha.requestTraceparent(header)) {
                            cl.track(ev);
                        }
                    }
                    Map<String, Object> body = (Map<String, Object>) e.seen.get(0).get("body");
                    assertEquals(((Map<String, Object>) c.get("expect")).get("traceparent"), body.get("traceparent"));
                } finally {
                    e.srv.stop(0);
                }
            }));
        }
        return tests;
    }

    @Test
    void requestScopeEnds() throws Exception {
        try (Bivrotha.Scope s = Bivrotha.requestTraceparent(TP)) {
            assertEquals(TP, Bivrotha.validTraceparent(TP));
        }
        ConformanceTest.FakeEdge e = edge(200, Map.of());
        try {
            Bivrotha cl = e.client();
            cl.setConsent("analytics");
            cl.track(new Bivrotha.Event("x"));
            assertFalse(((Map<String, Object>) e.seen.get(0).get("body")).containsKey("traceparent"));
        } finally {
            e.srv.stop(0);
        }
    }

    @Test
    void setSizesSendsEntriesWithoutUnsetKeys() throws Exception {
        ConformanceTest.FakeEdge e = edge(200, Map.of());
        try {
            Bivrotha cl = e.client();
            cl.setConsent("personalization");
            assertTrue(cl.setSizes("u1", List.of(
                new SizeEntry("shoes", "10.5", "us", "mens", null, null),
                new SizeEntry("tops", "M"))));
            Map<String, Object> seen = e.seen.get(0);
            assertEquals("PUT", seen.get("method"));
            Map<String, Object> shoes = new LinkedHashMap<>();
            shoes.put("domain", "shoes");
            shoes.put("value", "10.5");
            shoes.put("system", "us");
            shoes.put("scale", "mens");
            Map<String, Object> tops = new LinkedHashMap<>();
            tops.put("domain", "tops");
            tops.put("value", "M");
            assertEquals(Map.of("values", Map.of("sizes", List.of(shoes, tops))), seen.get("body"));
        } finally {
            e.srv.stop(0);
        }
    }

    @TestFactory
    List<DynamicTest> aliasVectors() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) ConformanceTest.section("alias").get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                List<Map<String, Object>> ex = (List<Map<String, Object>>) (List<?>) c.get("exchanges");
                List<Map<String, Object>> responses = new ArrayList<>();
                for (Map<String, Object> x : ex) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", x.get("status"));
                    r.put("body", x.get("response"));
                    responses.add(r);
                }
                if (responses.isEmpty()) { // never answered: the case sends nothing
                    Map<String, Object> none = new LinkedHashMap<>();
                    none.put("status", 500);
                    none.put("body", Map.of());
                    responses.add(none);
                }
                ConformanceTest.FakeEdge e = new ConformanceTest.FakeEdge(responses);
                try {
                    Bivrotha cl = e.client();
                    cl.setConsent(((List<Object>) c.get("consent")).toArray(new String[0]));
                    Map<String, Object> call = (Map<String, Object>) c.get("call");
                    Object got = null;
                    BivrothaException err = null;
                    try {
                        if (call.get("op").equals("alias")) {
                            got = cl.alias((String) call.get("anonymousId"), (String) call.get("accountId"), null);
                        } else {
                            got = cl.aliasBatch((List<Map<String, Object>>) call.get("pairs"),
                                    Boolean.TRUE.equals(call.get("dryRun")), null);
                        }
                    } catch (BivrothaException x) {
                        err = x;
                    }
                    assertEquals(ex.size(), e.seen.size(), "requests");
                    for (int i = 0; i < ex.size(); i++) {
                        Map<String, Object> req = (Map<String, Object>) ex.get(i).get("request");
                        assertEquals(req.get("method"), e.seen.get(i).get("method"));
                        assertEquals(req.get("path"), e.seen.get(i).get("path"));
                        assertEquals(Json.write(req.get("body")), Json.write(e.seen.get(i).get("body")));
                    }
                    if (c.get("error") != null) {
                        Map<String, Object> want = (Map<String, Object>) c.get("error");
                        assertTrue(err != null, "no error thrown");
                        assertEquals(((Number) want.get("status")).intValue(), err.status());
                        assertEquals(want.get("code"), err.code());
                    } else {
                        assertNull(err);
                        assertEquals(Json.write(c.get("result")), Json.write(got));
                    }
                } finally {
                    e.srv.stop(0);
                }
            }));
        }
        return tests;
    }

    @Test
    void aliasBatchChunksAndNumbersRowsOverTheWholeList() throws Exception {
        Map<String, Object> row = Map.of("index", 0, "status", "linked");
        Map<String, Object> counts = Map.of("linked", 1);
        Map<String, Object> reply = Map.of("results", List.of(row), "counts", counts, "dryRun", false);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("status", 200);
        r.put("body", reply);
        ConformanceTest.FakeEdge e = new ConformanceTest.FakeEdge(List.of(r));
        try {
            Bivrotha cl = e.client();
            cl.setConsent("personalization");
            List<Map<String, Object>> pairs = new ArrayList<>();
            for (int i = 0; i < 1001; i++) pairs.add(Map.of("anonymousId", "a" + i, "accountId", "u" + i));
            Map<String, Object> out = cl.aliasBatch(pairs, false, null);
            assertEquals(2, e.seen.size());
            assertEquals(1000, ((List<?>) ((Map<String, Object>) e.seen.get(0).get("body")).get("pairs")).size());
            List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("results");
            assertEquals(1000L, rows.get(1).get("index"));
            assertEquals(2L, ((Map<String, Object>) out.get("counts")).get("linked"));
        } finally {
            e.srv.stop(0);
        }
    }

    @TestFactory
    List<DynamicTest> ingestVectors() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) ConformanceTest.section("ingest").get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            Map<String, Object> call = (Map<String, Object>) c.get("call");
            Map<String, Object> options = (Map<String, Object>) call.get("options");
            boolean wait = options != null && "processed".equals(options.get("wait"));
            boolean defaults = "batch".equals(call.get("op")) && call.get("defaults") != null;
            if (!wait && !defaults) continue;
            tests.add(DynamicTest.dynamicTest((String) c.get("name"), () -> {
                ConformanceTest.FakeEdge e = edge(wait ? 200 : 202, wait ? c.get("response") : Map.of());
                try {
                    Bivrotha cl = e.client();
                    cl.setConsent(((List<Object>) c.get("consent")).toArray(new String[0]));
                    Map<String, Object> req = (Map<String, Object>) c.get("request");
                    if (wait) {
                        Number t = (Number) options.get("timeoutMs");
                        Map<String, Object> got = cl.waitProcessed(
                                new Bivrotha.Event((String) call.get("event"), (Map<String, Object>) call.get("props"),
                                        Bivrotha.Subject.account("u_1"), (String) call.get("purpose")),
                                t == null ? 0 : t.intValue());
                        assertTrue(ConformanceTest.subset(c.get("result"), got), "result = " + got);
                    } else {
                        Bivrotha.BatchDefaults d = new Bivrotha.BatchDefaults();
                        Map<String, Object> want = (Map<String, Object>) call.get("defaults");
                        d.context = (Map<String, Object>) want.get("context");
                        d.consentRef = (String) want.get("consentRef");
                        cl.batch(List.of(new Bivrotha.Event("a", null, Bivrotha.Subject.account("u_1"), null)), d);
                        assertEquals(Json.write(req.get("defaults")),
                                Json.write(((Map<String, Object>) e.seen.get(0).get("body")).get("defaults")));
                    }
                    assertEquals(req.get("path"), e.seen.get(0).get("path"));
                    assertEquals(req.get("query"), e.seen.get(0).get("query"));
                } finally {
                    e.srv.stop(0);
                }
            }));
        }
        return tests;
    }

    @Test
    void batchReceiptsCarryReplayedAndPayloadMismatches() throws Exception {
        Map<String, Object> dup = new LinkedHashMap<>();
        dup.put("index", 0);
        dup.put("status", "duplicate");
        dup.put("payloadMatches", false);
        dup.put("duplicateOf", "e0");
        dup.put("firstReceivedAt", "2026-01-01T00:00:00Z");
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("duplicate", 1);
        reply.put("replayed", true);
        reply.put("payloadMismatches", 1);
        reply.put("events", List.of(dup));
        ConformanceTest.FakeEdge e = edge(202, reply);
        try {
            Bivrotha cl = e.client();
            cl.setConsent("analytics");
            Map<String, Object> r = cl.batchReceipts(List.of(new Bivrotha.Event("a")), null);
            assertTrue(Bivrotha.replayed(r));
            assertEquals(1, Bivrotha.payloadMismatches(r));
            Map<String, Object> first = ((List<Map<String, Object>>) r.get("events")).get(0);
            assertEquals("e0", first.get("duplicateOf"));
            assertEquals(false, first.get("payloadMatches"));
            assertEquals(0, Bivrotha.payloadMismatches(Map.of()));
            assertFalse(Bivrotha.replayed(null));
            assertNull(cl.batchReceipts(List.of(new Bivrotha.Event("a", null, null, "advertising")), null));
        } finally {
            e.srv.stop(0);
        }
    }
}
