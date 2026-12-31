package ticketing.identity.domain;

import java.time.Instant;

public record OneTimeCode(String phone, String codeHash, Instant expiresAt) {
}
