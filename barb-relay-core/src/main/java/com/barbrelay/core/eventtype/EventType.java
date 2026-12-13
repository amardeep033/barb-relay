package com.barbrelay.core.eventtype;

import com.barbrelay.core.common.persistence.BaseEntity;
import jakarta.persistence.*;
import java.util.*;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

@SQLRestriction("deleted_at IS NULL")
@SQLDelete(sql = "UPDATE barb_relay_core.event_types SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?")
@Entity
@Table(name = "event_types")
public class EventType extends BaseEntity {
    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "description", nullable = true, length = 500)
    private String description;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public void updateDescription(String description) {
        this.description = description;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    @Column(name = "application_id", nullable = false)
    private UUID applicationId;

    public UUID getApplicationId() {
        return applicationId;
    }

    protected EventType() {
    }

    public EventType(UUID app_id, String name, String description) {
        this.applicationId = app_id;
        this.name = name;
        this.description = description;
    }
}
