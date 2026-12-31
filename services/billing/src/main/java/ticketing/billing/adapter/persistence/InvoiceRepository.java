package ticketing.billing.adapter.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.InvoiceStatus;

public interface InvoiceRepository extends JpaRepository<Invoice, UUID> {
    Optional<Invoice> findByOrderId(UUID orderId);
    List<Invoice> findByEventId(UUID eventId);
    List<Invoice> findByEventIdAndStatus(UUID eventId, InvoiceStatus status);
}
