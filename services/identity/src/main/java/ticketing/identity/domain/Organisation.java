package ticketing.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "organisations", schema = "identity")
public class Organisation {
    @Id
    @Column(nullable = false)
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrganisationStatus status;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @Column(name = "approved_by")
    private UUID approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Organisation() {}

    public static Organisation create(String name, UUID createdBy, Instant now) {
        Organisation org = new Organisation();
        org.id = UUID.randomUUID();
        org.name = name;
        org.status = OrganisationStatus.pending;
        org.createdBy = createdBy;
        org.createdAt = now;
        org.updatedAt = now;
        return org;
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public OrganisationStatus getStatus() { return status; }
    public UUID getCreatedBy() { return createdBy; }
    public UUID getApprovedBy() { return approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void decide(OrganisationStatus decision, UUID adminId, Instant now) {
        this.status = decision;
        this.approvedBy = adminId;
        this.approvedAt = decision == OrganisationStatus.approved ? now : null;
        this.updatedAt = now;
    }
}
