package ticketing.billing.app;

import java.util.UUID;

public record AuthPrincipal(String subject, String kind, UUID userId, boolean admin, UUID orgId) {
    public boolean isSession() {
        return "session".equals(kind) && userId != null;
    }

    public boolean isAdmin() {
        return isSession() && admin;
    }
}
