package com.barbrelay.core.endpoint;

import com.barbrelay.core.common.persistence.BaseEntity;
import com.barbrelay.core.eventtype.EventType;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

@SQLRestriction("deleted_at IS NULL")
@SQLDelete(sql = "UPDATE barb_relay_core.endpoints SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?")
@Entity
@Table(name = "endpoints")
public class Endpoint extends BaseEntity {
    @Column(name = "name", nullable = false, length = 120)
    private String name = "Endpoint";

    @Column(name = "url", nullable = false, length = 2048)
    private String url;

    @Column(name = "description", nullable = true, length = 500)
    private String description;

    @Column(name = "is_active", nullable = false)
    private boolean enabled = true;

    @Column(name = "rate_limit_per_second", nullable = false)
    private int rateLimitPerSecond = 10;
    @Column(name = "concurrency_limit", nullable = false)
    private int concurrencyLimit = 4;
    @Column(name = "timeout_ms", nullable = false)
    private int timeoutMs = 10000;
    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts = 5;
    @Column(name = "signing_secret_encrypted", columnDefinition = "text")
    private String signingSecretEncrypted;
    @Column(name = "signing_secret_version", nullable = false)
    private int signingSecretVersion;
    @Column(name = "signing_secret_rotated_at")
    private Instant signingSecretRotatedAt;

    public String getName() {
        return name;
    }

    public void updateName(String name) {
        this.name = name;
    }

    public String getUrl() {
        return url;
    }

    public void updateUrl(String url) {
        this.url = url;
    }

    public String getDescription() {
        return description;
    }

    public void updateDescription(String description) {
        this.description = description;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setActive(boolean active) {
        this.enabled = active;
    }

    public int getRateLimitPerSecond() {
        return rateLimitPerSecond;
    }
    public int getConcurrencyLimit() {
        return concurrencyLimit;
    }
    public int getTimeoutMs() {
        return timeoutMs;
    }
    public int getMaxAttempts() {
        return maxAttempts;
    }
    public String getSigningSecretEncrypted() {
        return signingSecretEncrypted;
    }
    public int getSigningSecretVersion() {
        return signingSecretVersion;
    }
    public Instant getSigningSecretRotatedAt() {
        return signingSecretRotatedAt;
    }

    public void configure(boolean enabled, int rate, int concurrency, int timeout, int attempts) {
        this.enabled = enabled;
        this.rateLimitPerSecond = rate;
        this.concurrencyLimit = concurrency;
        this.timeoutMs = timeout;
        this.maxAttempts = attempts;
    }

    public void rotateSigningSecret(String encrypted) {
        signingSecretEncrypted = encrypted;
        signingSecretVersion++;
        signingSecretRotatedAt = Instant.now();
    }

    @Column(name = "application_id", nullable = false)
    private UUID applicationId;

    public UUID getApplicationId() {
        return applicationId;
    }

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(name = "endpoint_event_types", joinColumns = @JoinColumn(name = "endpoint_id"), inverseJoinColumns = @JoinColumn(name = "event_type_id"))
    private Set<EventType> eventTypes = new HashSet<>();

    public Set<EventType> getEventTypes() {
        // Expose a read-only view so subscription changes use the explicit mutation method.
        return Collections.unmodifiableSet(eventTypes);
    }

    public void updateSubscriptions(Set<EventType> types) {
        // Copy caller-owned state so later mutations cannot alter persisted subscriptions.
        this.eventTypes = new HashSet<>(types);
    }

    protected Endpoint() {
    }

    public Endpoint(UUID app_id, String url, String description, Set<EventType> event_types) {
        this.applicationId = app_id;
        this.url = url;
        this.description = description;
        this.eventTypes = new HashSet<>(event_types);
    }

}
