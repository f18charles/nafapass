use rand::Rng;

/// Alphabet excludes look-alike characters: 0/O, 1/I.
pub const ALPHABET: &[u8] = b"23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
pub const CODE_LENGTH: usize = 12;

/// Generate a random 12-character human-friendly ticket code.
pub fn generate() -> String {
    let mut rng = rand::thread_rng();
    (0..CODE_LENGTH)
        .map(|_| ALPHABET[rng.gen_range(0..ALPHABET.len())] as char)
        .collect()
}

/// Normalise scanned or typed input: remove whitespace and uppercase.
pub fn normalize(input: &str) -> String {
    input
        .chars()
        .filter(|c| !c.is_whitespace())
        .flat_map(|c| c.to_uppercase())
        .collect()
}

/// Report whether a normalised value has the expected code format.
pub fn valid_format(code: &str) -> bool {
    code.len() == CODE_LENGTH && code.bytes().all(|byte| ALPHABET.contains(&byte))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generated_codes_are_twelve_valid_characters() {
        for _ in 0..200 {
            let code = generate();
            assert_eq!(code.len(), CODE_LENGTH);
            assert!(valid_format(&code), "invalid code generated: {code}");
            assert!(!code.contains('0'));
            assert!(!code.contains('O'));
            assert!(!code.contains('1'));
            assert!(!code.contains('I'));
        }
    }

    #[test]
    fn normalizes_lowercase_and_spaces() {
        assert_eq!(normalize(" ab cd-ef gh jk "), "ABCD-EFGHJK");
    }

    #[test]
    fn rejects_wrong_length_or_lookalikes() {
        assert!(!valid_format("SHORT"));
        assert!(!valid_format("ABCDEFGHJKL0"));
    }
}
