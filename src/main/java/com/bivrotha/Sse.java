package com.bivrotha;

import java.util.ArrayList;
import java.util.List;

/** Incremental server-sent-events parser: feed text chunks, get complete events. */
final class Sse {
    /** One event; id is empty when the server sent none. */
    static final class Event {
        final String event;
        final String id;
        final String data;

        Event(String event, String id, String data) {
            this.event = event;
            this.id = id;
            this.data = data;
        }

        @Override
        public String toString() { return event + "|" + id + "|" + data; }
    }

    private final StringBuilder buf = new StringBuilder();
    private String event = "message";
    private String id = "";
    private final List<String> data = new ArrayList<>();

    List<Event> feed(CharSequence chunk) {
        buf.append(chunk);
        List<Event> out = new ArrayList<>();
        int i;
        while ((i = buf.indexOf("\n")) >= 0) {
            String line = buf.substring(0, i);
            buf.delete(0, i + 1);
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.isEmpty()) {
                if (!data.isEmpty()) out.add(new Event(event, id, String.join("\n", data)));
                event = "message";
                id = "";
                data.clear();
            } else if (line.charAt(0) != ':') {
                int c = line.indexOf(':');
                String k = c < 0 ? line : line.substring(0, c);
                String v = c < 0 ? "" : line.substring(c + 1);
                if (v.startsWith(" ")) v = v.substring(1);
                if (k.equals("event")) event = v;
                else if (k.equals("id")) id = v;
                else if (k.equals("data")) data.add(v);
            }
        }
        return out;
    }
}
