package ticketing.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "organisation_members", schema = "identity")
public class OrganisationMember {
    @EmbeddedId
    private MemberId id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "removed_at")
    private Instant removedAt;

    protected OrganisationMember() {}

    public static OrganisationMember create(UUID orgId, UUID userId, Role role, Instant now) {
        OrganisationMember member = new OrganisationMember();
        member.id = new MemberId(orgId, userId);
        member.role = role;
        member.active = true;
        member.createdAt = now;
        return member;
    }

    public MemberId getId() { return id; }
    public UUID getOrgId() { return id.getOrgId(); }
    public UUID getUserId() { return id.getUserId(); }
    public Role getRole() { return role; }
    public boolean isActive() { return active; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getRemovedAt() { return removedAt; }

    public void reactivate(Role role, Instant now) {
        this.role = role;
        this.active = true;
        this.removedAt = null;
        this.createdAt = this.createdAt == null ? now : this.createdAt;
    }

    public void remove(Instant now) {
        this.active = false;
        this.removedAt = now;
    }

    @Embeddable
    public static class MemberId implements Serializable {
        @Column(name = "org_id", nullable = false)
        private UUID orgId;

        @Column(name = "user_id", nullable = false)
        private UUID userId;

        protected MemberId() {}

        public MemberId(UUID orgId, UUID userId) {
            this.orgId = orgId;
            this.userId = userId;
        }

        public UUID getOrgId() { return orgId; }
        public UUID getUserId() { return userId; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof MemberId that)) return false;
            return Objects.equals(orgId, that.orgId) && Objects.equals(userId, that.userId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(orgId, userId);
        }
    }
}
