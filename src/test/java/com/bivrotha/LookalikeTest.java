package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

/** The lookalike and recommend sections of sdk/conformance.json against a recording edge. */
@SuppressWarnings("unchecked")
class LookalikeTest {
    @TestFactory
    List<DynamicTest> conformance() throws Exception {
        Path p = Path.of("testdata/conformance.json");
        if (!Files.exists(p)) p = Path.of("../conformance.json");
        Map<String, Object> all = (Map<String, Object>) Json.parse(Files.readString(p));
        List<DynamicTest> tests = new ArrayList<>();
        for (String section : List.of("lookalike", "recommend")) {
            for (Object o : (List<Object>) ((Map<String, Object>) all.get(section)).get("cases")) {
                Map<String, Object> c = (Map<String, Object>) o;
                if (c.containsKey("visitorToken")) continue; // browser/mobile only: server SDKs send no visitor token
                tests.add(DynamicTest.dynamicTest(section + ": " + c.get("name"), () -> run(c)));
            }
        }
        return tests;
    }

    static void run(Map<String, Object> c) throws Throwable {
        List<Object> got = Collections.synchronizedList(new ArrayList<>());
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("method", ex.getRequestMethod());
            s.put("path", ex.getRequestURI().getPath());
            s.put("body", Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            got.add(s);
            byte[] resp = Json.write(c.get("response")).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(c.get("status") == null ? 200 : ((Number) c.get("status")).intValue(), resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        srv.start();
        try {
            Bivrotha cl = Bivrotha.builder().baseUrl("http://127.0.0.1:" + srv.getAddress().getPort()).apiKey("k").build();
            Map<String, Object> call = (Map<String, Object>) c.get("call");
            Map<String, Object> opts = (Map<String, Object>) call.get("options");
            Object[] out = new Object[1];
            Executable call0 = () -> out[0] = "lookalike".equals(call.get("op"))
                    ? cl.lookalike((Map<String, Object>) call.get("context"), opts)
                    : "recommend".equals(call.get("op")) ? recommend(cl, (Map<String, Object>) call.get("body"))
                    : cl.lookalikeScore((String) call.get("seed"), opts);
            if (Boolean.TRUE.equals(c.get("error"))) {
                assertThrows(IllegalArgumentException.class, call0);
                assertTrue(got.isEmpty());
                return;
            }
            if (c.get("error") instanceof Map) {
                Map<String, Object> want = (Map<String, Object>) c.get("error");
                BivrothaException e = assertThrows(BivrothaException.class, call0);
                assertEquals(((Number) want.get("status")).intValue(), e.status());
                assertEquals(want.get("code"), e.code());
                if (e.status() == 403) assertTrue(e instanceof ForbiddenException);
                assertEquals(List.of(c.get("request")), got);
                return;
            }
            call0.execute();
            assertEquals(c.get("result"), out[0]);
            assertEquals(List.of(c.get("request")), got);
        } finally {
            srv.stop(0);
        }
    }

    private static Map<String, Object> recommend(Bivrotha cl, Map<String, Object> body) throws Exception {
        Bivrotha.RecommendRequest r = new Bivrotha.RecommendRequest(null, null);
        r.extra.putAll(body);
        return cl.recommend(r);
    }
}
