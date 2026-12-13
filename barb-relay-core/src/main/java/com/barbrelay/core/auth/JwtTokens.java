package com.barbrelay.core.auth;

import com.barbrelay.core.common.DomainValues;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

@Component
public class JwtTokens {
    private static final String ROLE_CLAIM = "role";
    private static final String TOKEN_USE_CLAIM = "token_use";
    private static final String ACCESS_TOKEN = "access";
    private static final String ISSUER = "barb-relay";
    private static final String AUDIENCE = "barb-relay-dashboard";

    private final NimbusJwtEncoder encoder;
    private final NimbusJwtDecoder decoder;

    public JwtTokens(@Value("${app.auth.jwt-key:}") String configured,
            @Value("${app.auth.key-file:../.local/auth.key}") String filename) throws IOException {
        // All instances issuing or verifying access tokens must share this signing key.
        String encoded = configured;
        if (encoded.isBlank()) {
            Path path = Path.of(filename).toAbsolutePath();
            Files.createDirectories(path.getParent(),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            if (!Files.exists(path)) {
                Path temp = Files.createTempFile(path.getParent(), ".auth-", ".tmp",
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                try {
                    byte[] value = new byte[32];
                    new SecureRandom().nextBytes(value);
                    Files.writeString(temp, Base64.getEncoder().encodeToString(value));
                    try {
                        Files.move(temp, path);
                    } catch (FileAlreadyExistsException ignored) {
                    }
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            encoded = Files.readString(path).strip();
        }
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length != 32)
            throw new IllegalArgumentException("AUTH_JWT_KEY must contain 32 Base64-encoded bytes");
        var jwt_signing_key = new SecretKeySpec(bytes, "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(jwt_signing_key));
        decoder = NimbusJwtDecoder.withSecretKey(jwt_signing_key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(ISSUER), this::validateClaims));
    }

    public String issue(JwtUser authenticated_user) {
        var claims = JwtClaimsSet.builder().issuer(ISSUER).subject(authenticated_user.id().toString())
                .id(authenticated_user.tokenId().toString()).issuedAt(Instant.now()).expiresAt(authenticated_user.expiresAt())
                .audience(List.of(AUDIENCE)).claim(ROLE_CLAIM, authenticated_user.role()).claim(TOKEN_USE_CLAIM, ACCESS_TOKEN)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    public Jwt decode(String value) {
        return decoder.decode(value);
    }

    public JwtUser authenticate(String value) {
        var jwt = decode(value);
        return new JwtUser(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString(ROLE_CLAIM),
                UUID.fromString(jwt.getId()), jwt.getExpiresAt());
    }

    private OAuth2TokenValidatorResult validateClaims(Jwt jwt) {
        try {
            UUID.fromString(jwt.getSubject());
            UUID.fromString(jwt.getId());
            Object role = jwt.getClaims().get(ROLE_CLAIM);
            if (!(role instanceof String) || !Set.of(DomainValues.USER, DomainValues.ADMIN).contains(role)
                    || !ACCESS_TOKEN.equals(jwt.getClaims().get(TOKEN_USE_CLAIM))
                    || !jwt.getAudience().contains(AUDIENCE)
                    || jwt.getIssuedAt() == null || jwt.getExpiresAt() == null
                    || !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
                    || jwt.getIssuedAt().isAfter(Instant.now().plusSeconds(30)))
                throw new IllegalArgumentException();
            return OAuth2TokenValidatorResult.success();
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return OAuth2TokenValidatorResult
                    .failure(new OAuth2Error("invalid_token", "Required access-token claims are invalid", null));
        }
    }
}
