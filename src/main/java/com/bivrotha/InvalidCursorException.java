package com.bivrotha;

import java.util.Map;

/** 400 whose fields carry rule invalid_cursor: restart the list without a cursor. Code {@code invalid_cursor}. */
public class InvalidCursorException extends BivrothaException {
    InvalidCursorException(int status, String body, Map<?, ?> j) {
        super(status, body, j, "invalid_cursor");
    }
}
