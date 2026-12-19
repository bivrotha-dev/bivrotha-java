package com.bivrotha;

import java.util.Map;

/** 403; {@link #code()} keeps the API code, e.g. {@code server_only}, {@code forbidden}. */
public class ForbiddenException extends BivrothaException {
    ForbiddenException(int status, String body, Map<?, ?> j) {
        super(status, body, j, null);
    }
}
