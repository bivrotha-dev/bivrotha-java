package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import org.junit.jupiter.api.Test;

class EnvTest {
    @Test
    void newNamesWinOverNet() {
        Map<String, String> env = Map.of("NET_ORG", "old");
        assertEquals("old", Bivrotha.envDefault("ORG", env::get));
        env = Map.of("NET_ORG", "old", "BIVROTHA_ORG", "new");
        assertEquals("new", Bivrotha.envDefault("ORG", env::get));
        env = Map.of("NET_API_TOKEN", "legacy");
        assertEquals("legacy", Bivrotha.envDefault("TOKEN", env::get));
        assertNull(Bivrotha.envDefault("ORG", Map.of("BIVROTHA_ORG", "")::get));
    }

    @Test
    void edgeUrlIsOptional() throws Exception {
        java.lang.reflect.Field f = Bivrotha.class.getDeclaredField("baseUrl");
        f.setAccessible(true);
        assertEquals(Bivrotha.DEFAULT_EDGE_URL, f.get(Bivrotha.builder().apiKey("bvk_x").build()));
    }

    @Test
    void apiKeyPrefixWarnsOnce() {
        java.io.PrintStream prev = System.err;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(buf, true));
        try {
            Bivrotha.builder().apiKey("bvk_x").build();
            assertEquals("", buf.toString());
            Bivrotha.builder().apiKey("bvp_x").build();
        } finally {
            System.setErr(prev);
        }
        assertEquals("bivrotha: apiKey: expected a bvk_ secret key" + System.lineSeparator(), buf.toString());
    }
}
