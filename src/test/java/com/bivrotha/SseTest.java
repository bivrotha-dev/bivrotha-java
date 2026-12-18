package com.bivrotha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SseTest {
    @Test
    void parsesSplitChunks() {
        Sse p = new Sse();
        assertTrue(p.feed("event: change\nid: 7\nda").isEmpty());
        List<Sse.Event> evs = p.feed("ta: {\"a\":1}\n\n: ping\n\nevent: change\r\ndata: x\r\n\r\n");
        assertEquals("[change|7|{\"a\":1}, change||x]", evs.toString());
    }
}
