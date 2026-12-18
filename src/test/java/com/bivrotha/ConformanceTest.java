package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

@SuppressWarnings("unchecked")
class ConformanceTest {
    private static final Pattern V7 =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private static final class Seen {
        String path, auth, key;
        Map<String, Object> body;
    }

    static boolean subset(Object want, Object got) {
        if (!(want instanceof Map)) return Objects.equals(want, got);
        if (!(got instanceof Map)) return false;
        for (Map.Entry<String, Object> e : ((Map<String, Object>) want).entrySet()) {
            if (!subset(e.getValue(), ((Map<String, Object>) got).get(e.getKey()))) return false;
        }
        return true;
    }

    private static String str(Object o) { return o == null ? null : (String) o; }

    @Test
    void uuidIsV7() {
        assertTrue(V7.matcher(Bivrotha.uuid()).matches());
    }

    @Test
    void jsonRoundTrip() {
        String s = "{\"a\":[1,2.5,\"x\\\"\\n\",true,null],\"b\":{}}";
        assertEquals(s, Json.write(Json.parse(s)));
    }

    @TestFactory
    List<DynamicTest> conformance() throws IOException {
        Path p = Path.of("testdata/conformance.json");
        if (!Files.exists(p)) p = Path.of("../conformance.json");
        Map<String, Object> f = (Map<String, Object>) ((Map<String, Object>) Json.parse(Files.readString(p))).get("server");
        String edgeUrl = System.getenv("BV_EDGE_URL");
        String propId = System.getenv("BV_PROPERTY_ID");
        String propSecret = System.getenv("BV_PROPERTY_SECRET");
        boolean live = edgeUrl != null && !edgeUrl.isEmpty() && propId != null && !propId.isEmpty()
                && propSecret != null && !propSecret.isEmpty();
        List<DynamicTest> tests = new ArrayList<>();
        for (Object o : (List<Object>) f.get("cases")) {
            Map<String, Object> c = (Map<String, Object>) o;
            for (String mode : List.of("fake", "live")) {
                if (mode.equals("live") && !(live && Boolean.TRUE.equals(c.get("live")))) continue;
                tests.add(DynamicTest.dynamicTest(c.get("name") + "/" + mode,
                        () -> run(c, mode, edgeUrl, propId, propSecret)));
            }
        }
        return tests;
    }

    private static void run(Map<String, Object> c, String mode, String edgeUrl, String propId, String propSecret)
            throws Exception {
        List<Seen> got = Collections.synchronizedList(new ArrayList<>());
        List<Object> responses = (List<Object>) c.get("responses");
        HttpClient upstream = HttpClient.newHttpClient();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            byte[] b = ex.getRequestBody().readAllBytes();
            Seen s = new Seen();
            s.path = ex.getRequestURI().getPath();
            s.auth = ex.getRequestHeaders().getFirst("authorization");
            s.key = ex.getRequestHeaders().getFirst("idempotency-key");
            try {
                Object parsed = Json.parse(new String(b, StandardCharsets.UTF_8));
                if (parsed instanceof Map) s.body = (Map<String, Object>) parsed;
            } catch (IllegalArgumentException ignored) {
                // non-JSON body: leave null
            }
            got.add(s);
            int code;
            byte[] resp = "{}".getBytes(StandardCharsets.UTF_8);
            if (mode.equals("live")) { // forward to the real edge and relay its answer
                HttpRequest.Builder up = HttpRequest.newBuilder(URI.create(edgeUrl + s.path))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(b));
                for (String h : List.of("content-type", "x-bivrotha-property", "x-bivrotha-secret", "idempotency-key")) {
                    String v = ex.getRequestHeaders().getFirst(h);
                    if (v != null) up.header(h, v);
                }
                try {
                    HttpResponse<byte[]> res = upstream.send(up.build(), HttpResponse.BodyHandlers.ofByteArray());
                    code = res.statusCode();
                    resp = res.body();
                } catch (Exception e) {
                    code = 502;
                }
            } else {
                code = ((Number) responses.get(got.size() - 1)).intValue();
            }
            ex.sendResponseHeaders(code, resp.length == 0 ? -1 : resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        srv.start();
        try {
            Bivrotha.Builder b = Bivrotha.builder()
                    .baseUrl("http://127.0.0.1:" + srv.getAddress().getPort())
                    .apiKey("k")
                    .sleep(ms -> {});
            if (mode.equals("live")) b.apiKey(propSecret).propertyId(propId);
            Bivrotha cl = b.build();
            List<Object> consent = (List<Object>) c.get("consent");
            if (consent != null) cl.setConsent(consent.toArray(new String[0]));

            Exception gotErr = null;
            for (Object co : (List<Object>) c.get("calls")) {
                Map<String, Object> call = (Map<String, Object>) co;
                try {
                    switch ((String) call.get("op")) {
                        case "track": {
                            Map<String, Object> sub = (Map<String, Object>) call.get("subject");
                            Bivrotha.Subject subject = sub == null ? null
                                    : new Bivrotha.Subject(str(sub.get("accountId")), str(sub.get("anonymousId")));
                            cl.track(new Bivrotha.Event(str(call.get("event")),
                                    (Map<String, Object>) call.get("props"), subject, str(call.get("purpose"))));
                            break;
                        }
                        case "batch": {
                            List<Bivrotha.Event> evs = new ArrayList<>();
                            for (Object eo : (List<Object>) call.get("events")) {
                                Map<String, Object> e = (Map<String, Object>) eo;
                                evs.add(new Bivrotha.Event(str(e.get("event")), null, null, str(e.get("purpose"))));
                            }
                            cl.batch(evs);
                            break;
                        }
                        default: {
                            Map<String, Object> ct = (Map<String, Object>) call.get("contact");
                            Bivrotha.Contact contact = ct == null ? null
                                    : new Bivrotha.Contact(str(ct.get("email")), str(ct.get("phone")));
                            cl.identify(Bivrotha.Subject.account(str(call.get("accountId"))), contact, null, "");
                        }
                    }
                } catch (Exception e) {
                    gotErr = e;
                }
            }

            assertEquals(((Number) c.get("requests")).intValue(), got.size(), "requests");
            Number errorStatus = (Number) c.get("errorStatus");
            if (errorStatus != null) {
                if (!(gotErr instanceof BivrothaException)
                        || ((BivrothaException) gotErr).status() != errorStatus.intValue()) {
                    fail("err = " + gotErr);
                }
            } else {
                final Exception err = gotErr;
                assertNull(err, () -> "unexpected error: " + err);
            }
            if (Boolean.TRUE.equals(c.get("sameIdempotencyKey"))) {
                assertEquals(got.get(0).key, got.get(1).key, "idempotency key changed across retry");
            }
            String path = str(c.get("path"));
            if (path != null) {
                assertEquals(path, got.get(0).path);
                if (!mode.equals("live")) assertEquals("Bearer k", got.get(0).auth);
            }
            if (Boolean.TRUE.equals(c.get("uuidv7"))) {
                assertTrue(V7.matcher(String.valueOf(got.get(0).body.get("eventId"))).matches(),
                        "eventId not uuidv7: " + got.get(0).body.get("eventId"));
            }
            Object body = c.get("body");
            if (body != null) assertTrue(subset(body, got.get(0).body), "body = " + got.get(0).body);
            List<Object> batchEvents = (List<Object>) c.get("batchEvents");
            if (batchEvents != null) {
                List<Object> names = new ArrayList<>();
                for (Object e : (List<Object>) got.get(0).body.get("events")) {
                    names.add(((Map<String, Object>) e).get("eventName"));
                }
                assertEquals(batchEvents, names);
            }
        } finally {
            srv.stop(0);
        }
    }
}
