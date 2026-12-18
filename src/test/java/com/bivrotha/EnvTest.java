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
}
