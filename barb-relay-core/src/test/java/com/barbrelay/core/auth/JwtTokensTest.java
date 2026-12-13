package com.barbrelay.core.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.JwtException;
import static org.junit.jupiter.api.Assertions.*;

class JwtTokensTest {
    @TempDir Path directory;
    private JwtUser user(Instant expiresAt) {
        return new JwtUser(UUID.randomUUID(), "USER", UUID.randomUUID(), expiresAt);
    }
    private JwtTokens tokens(String file) throws Exception {
        return new JwtTokens("", directory.resolve(file).toString());
    }
    @Test void persistsTheSigningKeyAcrossRestartsWithoutPersistingTheToken() throws Exception {
        var first = tokens("auth.key");
        var user = user(Instant.now().plusSeconds(3600));
        String token = first.issue(user);
        var decoded = tokens("auth.key").decode(token);
        assertEquals(user.id().toString(), decoded.getSubject());
        assertEquals(user.tokenId().toString(), decoded.getId());
        assertEquals("barb-relay", decoded.getClaimAsString("iss"));
        assertFalse(decoded.hasClaim("password"));
        assertEquals("USER",decoded.getClaimAsString("role"));
        assertEquals("USER",tokens("auth.key").authenticate(token).role());
        assertTrue(decoded.getAudience().contains("barb-relay-dashboard"));
    }
    @Test void rejectsModifiedPayloadWithOriginalSignature() throws Exception {
        var tokens = tokens("auth.key");
        String[] parts = tokens.issue(user(Instant.now().plusSeconds(3600))).split("\\.");
        parts[1] = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"sub\":\"admin\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(JwtException.class, () -> tokens.decode(String.join(".", parts)));
    }
    @Test void rejectsExpiredJwtEvenWithValidSignature() throws Exception {
        var tokens = tokens("auth.key");
        var claims = new JWTClaimsSet.Builder().issuer("barb-relay").audience("barb-relay-dashboard").claim("role","USER").claim("token_use","access")
                .subject(UUID.randomUUID().toString()).jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(Instant.now().minusSeconds(600)))
                .expirationTime(Date.from(Instant.now().minusSeconds(300))).build();
        var signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        byte[] key = Base64.getDecoder().decode(Files.readString(directory.resolve("auth.key")));
        signed.sign(new MACSigner(key));
        String token = signed.serialize();
        assertThrows(JwtException.class, () -> tokens.decode(token));
    }
    @Test void rejectsAnotherServersSigningKey() throws Exception {
        String token = tokens("first.key").issue(user(Instant.now().plusSeconds(3600)));
        var other = tokens("other.key");
        assertThrows(JwtException.class, () -> other.decode(token));
    }
    @Test void refusesUndersizedConfiguredKey() {
        assertThrows(IllegalArgumentException.class, () -> new JwtTokens(Base64.getEncoder().encodeToString(new byte[16]), "unused"));
    }
    private String signedToken(String role,String audience,String issuer,boolean includeRole) throws Exception {
        tokens("auth.key");
        var claims=new JWTClaimsSet.Builder().issuer(issuer).audience(audience)
                .subject(UUID.randomUUID().toString()).jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(Instant.now())).expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .claim("token_use","access");
        if(includeRole) claims.claim("role",role);
        var signed=new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),claims.build());
        signed.sign(new MACSigner(Base64.getDecoder().decode(Files.readString(directory.resolve("auth.key")))));
        return signed.serialize();
    }
    @Test void rejectsLegacyTokensWithoutSignedRole() throws Exception {
        var tokens=tokens("auth.key");var token=signedToken("USER","barb-relay-dashboard","barb-relay",false);
        assertThrows(JwtException.class,()->tokens.authenticate(token));
    }
    @Test void rejectsUnknownRoleWrongAudienceAndWrongIssuer() throws Exception {
        var tokens=tokens("auth.key");
        for(var token:List.of(signedToken("SUPERADMIN","barb-relay-dashboard","barb-relay",true),
                signedToken("USER","another-service","barb-relay",true),signedToken("APP_ADMIN","barb-relay-dashboard","another-issuer",true))) {
            assertThrows(JwtException.class,()->tokens.authenticate(token));
        }
    }
}
