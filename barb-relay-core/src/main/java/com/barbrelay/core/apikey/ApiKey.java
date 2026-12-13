package com.barbrelay.core.apikey;

import com.barbrelay.core.common.persistence.BaseEntity;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

@SQLRestriction("deleted_at IS NULL")
@SQLDelete(sql = "UPDATE barb_relay_core.api_keys SET deleted_at = CURRENT_TIMESTAMP, revoked_at = COALESCE(revoked_at, CURRENT_TIMESTAMP) WHERE id = ?")
@Entity
@Table(name = "api_keys")
public class ApiKey extends BaseEntity {
    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "key_hash", nullable = false, unique = true, length = 64)
    private String keyHash;

    @Column(name = "key_prefix", nullable = false, length = 16)
    private String keyPrefix;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "replaced_by_id")
    private UUID replacedById;

    public String getName() {
        return name;
    }

    public void updateName(String name) {
        this.name = name;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public void revoke() {
        if (revokedAt == null)
            revokedAt = Instant.now();
    }

    public UUID getReplacedById() {
        return replacedById;
    }

    public void replaceWith(UUID replacement_id) {
        revoke();
        replacedById = replacement_id;
    }

    @Column(name = "application_id", nullable = false)
    private UUID applicationId;

    public UUID getApplicationId() {
        return applicationId;
    }

    protected ApiKey() {
    }

    public ApiKey(UUID app_id, String name, String key_hash, String key_prefix) {
        this.applicationId = app_id;
        this.name = name;
        this.keyHash = key_hash;
        this.keyPrefix = key_prefix;
    }

}
