package ticketing.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users", schema = "identity")
public class User {
    @Id
    @Column(nullable = false)
    private UUID id;

    @Column(nullable = false)
    private String email;

    @Column(name = "email_normalized", nullable = false, unique = true)
    private String emailNormalized;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    private String phone;

    @Column(name = "phone_verified_at")
    private Instant phoneVerifiedAt;

    @Column(name = "is_admin", nullable = false)
    private boolean admin;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected User() {}

    public static User create(String email, String emailNormalized, String passwordHash, String phone, Instant now) {
        User user = new User();
        user.id = UUID.randomUUID();
        user.email = email;
        user.emailNormalized = emailNormalized;
        user.passwordHash = passwordHash;
        user.phone = phone;
        user.createdAt = now;
        user.updatedAt = now;
        return user;
    }

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public String getEmailNormalized() { return emailNormalized; }
    public String getPasswordHash() { return passwordHash; }
    public Instant getEmailVerifiedAt() { return emailVerifiedAt; }
    public String getPhone() { return phone; }
    public Instant getPhoneVerifiedAt() { return phoneVerifiedAt; }
    public boolean isAdmin() { return admin; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void markEmailVerified(Instant now) {
        this.emailVerifiedAt = now;
        this.updatedAt = now;
    }

    public void setPhone(String phone, Instant now) {
        this.phone = phone;
        this.phoneVerifiedAt = null;
        this.updatedAt = now;
    }

    public void markPhoneVerified(Instant now) {
        this.phoneVerifiedAt = now;
        this.updatedAt = now;
    }

    public void setPasswordHash(String passwordHash, Instant now) {
        this.passwordHash = passwordHash;
        this.updatedAt = now;
    }
}
