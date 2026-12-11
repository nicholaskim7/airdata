package org.example.airdata.api;

import java.io.IOException;

/** Supplies a valid Google access token: from the local token file (CLI) or from a user's row (web). */
public interface TokenProvider {
    String accessToken() throws IOException, InterruptedException;
}
