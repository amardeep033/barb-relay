package com.barbrelay.core.user;

import com.barbrelay.core.common.DomainValues;
import com.barbrelay.core.common.persistence.BaseEntity;
import jakarta.persistence.*;
import java.util.*;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

@SQLRestriction("deleted_at IS NULL")
@SQLDelete(sql = "UPDATE barb_relay_core.users SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?")
@Entity
@Table(name = "users")
public class UserAccount extends BaseEntity {
    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "email", nullable = false, length = 320)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "role", nullable = false, length = 16)
    private String role = DomainValues.USER;

    public String getName() {
        return name;
    }

    public void updateName(String name) {
        this.name = name;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void changePasswordHash(String password_hash) {
        this.passwordHash = password_hash;
    }

    public String getRole() {
        return role;
    }

    public void changeRole(String role) {
        this.role = role;
    }

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    public UUID getClientId() {
        return clientId;
    }

    public void assignClient(UUID client_id) {
        this.clientId = client_id;
    }

    protected UserAccount() {
    }

    public UserAccount(String name, String email, String password_hash) {
        this.name = name;
        this.email = email;
        this.passwordHash = password_hash;
    }

}
