package com.barbrelay.contracts.auth;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class InternalServiceTokenTest {
    @TempDir Path directory;

    @Test
    void independentInstancesReadTheSamePersistedCredential() throws Exception {
        Path keyFile = directory.resolve("internal.key");
        var first = new InternalServiceToken("", keyFile.toString());
        var second = new InternalServiceToken("", keyFile.toString());
        assertEquals(first.value(), second.value());
        assertTrue(second.matches("Bearer " + first.value()));
        assertFalse(second.matches("Bearer wrong-token"));
        assertFalse(second.matches(null));
    }

    @Test
    void configuredCredentialNeedsNoKeyFileAndInvalidValuesAreRejected() throws Exception {
        Path keyFile = directory.resolve("unused.key");
        String configured = "a".repeat(32);
        var token = new InternalServiceToken(configured, keyFile.toString());
        assertTrue(token.matches("Bearer " + configured));
        assertFalse(Files.exists(keyFile));
        assertThrows(IllegalArgumentException.class, () -> new InternalServiceToken("short", keyFile.toString()));
    }
}
