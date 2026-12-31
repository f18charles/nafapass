package ticketing.identity.domain;

import java.util.regex.Pattern;

public final class PhoneNormalizer {
    private static final Pattern KENYA_MOBILE = Pattern.compile("^\\+254[17]\\d{8}$");

    private PhoneNormalizer() {}

    /**
     * Canonicalises Kenyan mobile formats (07XXXXXXXX, 01XXXXXXXX, 2547XXXXXXXX,
     * +2547XXXXXXXX) to +254XXXXXXXX. Returns null for invalid input.
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim().replaceAll("[\\s\\-()]", "");
        if (cleaned.isEmpty()) {
            return null;
        }
        String canonical;
        if (cleaned.startsWith("+")) {
            canonical = "+" + cleaned.substring(1).replaceAll("\\D", "");
        } else if (cleaned.startsWith("00")) {
            canonical = "+" + cleaned.substring(2).replaceAll("\\D", "");
        } else if (cleaned.matches("\\d+")) {
            if (cleaned.length() == 10 && (cleaned.startsWith("07") || cleaned.startsWith("01"))) {
                canonical = "+254" + cleaned.substring(1);
            } else if (cleaned.length() == 12 && cleaned.startsWith("254")) {
                canonical = "+" + cleaned;
            } else if (cleaned.length() == 9 && (cleaned.startsWith("7") || cleaned.startsWith("1"))) {
                canonical = "+254" + cleaned;
            } else {
                return null;
            }
        } else {
            return null;
        }
        return KENYA_MOBILE.matcher(canonical).matches() ? canonical : null;
    }
}
