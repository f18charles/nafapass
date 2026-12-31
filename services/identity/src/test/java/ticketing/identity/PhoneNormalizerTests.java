package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import ticketing.identity.domain.PhoneNormalizer;

class PhoneNormalizerTests {
    @Test
    void normalisesKenyanFormatsToSameCanonicalValue() {
        assertThat(PhoneNormalizer.normalize("0712345678")).isEqualTo("+254712345678");
        assertThat(PhoneNormalizer.normalize("+254712345678")).isEqualTo("+254712345678");
        assertThat(PhoneNormalizer.normalize("254712345678")).isEqualTo("+254712345678");
        assertThat(PhoneNormalizer.normalize("712345678")).isEqualTo("+254712345678");
        assertThat(PhoneNormalizer.normalize("0112345678")).isEqualTo("+254112345678");
        assertThat(PhoneNormalizer.normalize(" 0712 345 678 ")).isEqualTo("+254712345678");
    }

    @Test
    void rejectsInvalidPhoneNumbers() {
        assertThat(PhoneNormalizer.normalize(null)).isNull();
        assertThat(PhoneNormalizer.normalize("")).isNull();
        assertThat(PhoneNormalizer.normalize("abc")).isNull();
        assertThat(PhoneNormalizer.normalize("+12345")).isNull();
        assertThat(PhoneNormalizer.normalize("0812345678")).isNull();
    }
}
