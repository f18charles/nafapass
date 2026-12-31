package ticketing.billing.web;

import jakarta.servlet.http.HttpServletRequest;

public final class RequestIds {
    private RequestIds() {}

    public static String from(HttpServletRequest request) {
        Object value = request.getAttribute(RequestIdFilter.ATTRIBUTE);
        return value == null ? java.util.UUID.randomUUID().toString() : value.toString();
    }
}
