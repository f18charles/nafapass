use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::{Aes256Gcm, Nonce};
use anyhow::{bail, Result};
use hmac::{Hmac, Mac};
use sha2::Sha256;
use uuid::Uuid;

type HmacSha256 = Hmac<Sha256>;

#[derive(Clone)]
pub struct HolderIdCrypto {
    key: [u8; 32],
    limit_key: [u8; 32],
}

impl HolderIdCrypto {
    pub fn new(key: [u8; 32]) -> Self {
        let mut mac = <HmacSha256 as Mac>::new_from_slice(&key).expect("HMAC accepts any key");
        mac.update(b"holder-id-limit");
        let result = mac.finalize().into_bytes();
        let mut limit_key = [0u8; 32];
        limit_key.copy_from_slice(&result);
        Self { key, limit_key }
    }

    pub fn hash(&self, value: &str) -> Vec<u8> {
        if value.is_empty() {
            return Vec::new();
        }
        let mut mac =
            <HmacSha256 as Mac>::new_from_slice(&self.limit_key).expect("HMAC accepts any key");
        mac.update(value.as_bytes());
        mac.finalize().into_bytes().to_vec()
    }

    pub fn hash_hex(&self, value: &str) -> String {
        hex::encode(self.hash(value))
    }

    pub fn encrypt(&self, value: &str) -> Result<Vec<u8>> {
        if value.is_empty() {
            return Ok(Vec::new());
        }
        let cipher = Aes256Gcm::new_from_slice(&self.key)
            .map_err(|_| anyhow::anyhow!("invalid holder id encryption key"))?;
        let nonce_bytes = Uuid::new_v4().into_bytes();
        let nonce = Nonce::from_slice(&nonce_bytes[..12]);
        let ciphertext = cipher
            .encrypt(nonce, value.as_bytes())
            .map_err(|_| anyhow::anyhow!("holder id encryption failed"))?;
        let mut out = Vec::with_capacity(12 + ciphertext.len());
        out.extend_from_slice(&nonce_bytes[..12]);
        out.extend_from_slice(&ciphertext);
        Ok(out)
    }

    pub fn decrypt(&self, blob: &[u8]) -> Result<String> {
        if blob.is_empty() {
            return Ok(String::new());
        }
        if blob.len() < 12 {
            bail!("holder id ciphertext is too short");
        }
        let cipher = Aes256Gcm::new_from_slice(&self.key)
            .map_err(|_| anyhow::anyhow!("invalid holder id encryption key"))?;
        let nonce = Nonce::from_slice(&blob[..12]);
        let plaintext = cipher
            .decrypt(nonce, &blob[12..])
            .map_err(|_| anyhow::anyhow!("holder id decryption failed"))?;
        String::from_utf8(plaintext).map_err(|_| anyhow::anyhow!("holder id is not valid UTF-8"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encrypts_with_unique_nonces_and_hashes_with_keyed_mac() {
        let crypto = HolderIdCrypto::new([0x11; 32]);
        let encrypted_a = crypto.encrypt("ID-123").unwrap();
        let encrypted_b = crypto.encrypt("ID-123").unwrap();
        assert_ne!(encrypted_a, encrypted_b);
        assert!(!encrypted_a.windows(6).any(|window| window == b"ID-123"));
        assert_eq!(crypto.decrypt(&encrypted_a).unwrap(), "ID-123");
        assert_eq!(crypto.decrypt(&encrypted_b).unwrap(), "ID-123");

        let hash_a = crypto.hash("ID-123");
        let hash_b = HolderIdCrypto::new([0x22; 32]).hash("ID-123");
        assert_eq!(hash_a, crypto.hash("ID-123"));
        assert_ne!(hash_a, hash_b);
        assert!(crypto.hash("").is_empty());
    }
}
