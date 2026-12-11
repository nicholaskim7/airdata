package org.example.airdata.api;

import java.io.IOException;

/** The user's Google authorization is gone (expired or revoked refresh token): they must sign in again. */
public class AuthException extends IOException {
    public AuthException(String message) {
        super(message);
    }
}
