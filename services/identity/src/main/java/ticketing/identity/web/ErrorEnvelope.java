package ticketing.identity.web;

public record ErrorEnvelope(String code, String message, String request_id) {
}
