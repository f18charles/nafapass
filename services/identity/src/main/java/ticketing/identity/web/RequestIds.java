package ticketing.identity.web;

import jakarta.servlet.http.HttpServletRequest;

public final class RequestIds {
    private RequestIds() {}

    public static String from(HttpServletRequest request) {
        Object value = request.getAttribute(RequestIdFilter.ATTRIBUTE);
        return value == null ? "" : value.toString();
    }
}
