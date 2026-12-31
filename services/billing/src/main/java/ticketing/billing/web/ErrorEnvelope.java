package ticketing.billing.web;

public record ErrorEnvelope(String code, String message, String request_id) {}
