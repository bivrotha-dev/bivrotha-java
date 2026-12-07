package com.bivrotha;

import java.io.IOException;

/** Thrown for non-retryable (or exhausted) HTTP failures. */
public final class BivrothaException extends IOException {
    private final int status;
    private final String body;

    public BivrothaException(int status, String body) {
        super("bivrotha: http " + status + ": " + body);
        this.status = status;
        this.body = body;
    }

    public int status() { return status; }

    public String body() { return body; }
}
