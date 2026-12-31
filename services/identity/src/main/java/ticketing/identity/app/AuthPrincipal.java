package ticketing.identity.app;

import java.util.UUID;

public record AuthPrincipal(String subject, String kind, UUID userId, UUID orgId, String phone, boolean admin) {
    public boolean isGuest() {
        return "guest".equals(kind);
    }

    public boolean isSession() {
        return "session".equals(kind) && userId != null;
    }

    public boolean isAdmin() {
        return isSession() && admin;
    }
}
