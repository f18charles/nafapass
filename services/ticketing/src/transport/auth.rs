use std::sync::Arc;
use std::time::{Duration, Instant};

use axum::http::{header, HeaderMap};
use jsonwebtoken::jwk::Jwk;
use jsonwebtoken::{decode, decode_header, Algorithm, DecodingKey, Validation};
use serde::Deserialize;
use tokio::sync::RwLock;

use crate::config::Config;
use crate::error::{AppError, CodedError};

const DEV_STAFF_ID: &str = "00000000-0000-4000-8000-000000000002";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TokenKind {
    Session,
    Guest,
}

#[derive(Debug, Clone)]
pub struct AuthContext {
    pub subject: String,
    pub org_id: Option<String>,
    pub phone: Option<String>,
    pub national_id: Option<String>,
    pub kind: TokenKind,
    pub anonymous: bool,
}

impl AuthContext {
    pub fn dev_staff() -> Self {
        Self {
            subject: DEV_STAFF_ID.to_string(),
            org_id: None,
            phone: None,
            national_id: None,
            kind: TokenKind::Session,
            anonymous: true,
        }
    }

    pub fn phone(&self) -> &str {
        self.phone.as_deref().unwrap_or("")
    }

    pub fn national_id(&self) -> &str {
        self.national_id.as_deref().unwrap_or("")
    }
}

#[derive(Debug, Deserialize)]
struct Claims {
    sub: Option<String>,
    #[serde(rename = "exp")]
    _exp: usize,
    kind: Option<String>,
    org_id: Option<String>,
    phone: Option<String>,
    national_id: Option<String>,
    passport_number: Option<String>,
}

#[derive(Debug, Deserialize)]
struct JwksResponse {
    keys: Vec<Jwk>,
}

struct CachedJwks {
    fetched_at: Instant,
    keys: Vec<Jwk>,
}

pub struct AuthVerifier {
    config: Arc<Config>,
    http: reqwest::Client,
    jwks: RwLock<Option<CachedJwks>>,
}

impl AuthVerifier {
    pub fn new(config: Arc<Config>) -> Self {
        Self {
            config,
            http: reqwest::Client::new(),
            jwks: RwLock::new(None),
        }
    }

    pub async fn authenticate(&self, headers: &HeaderMap) -> Result<AuthContext, CodedError> {
        if self.config.auth_disabled {
            return Ok(AuthContext::dev_staff());
        }

        let token = bearer_token(headers).ok_or_else(|| {
            AppError::with_code("ticketing.unauthenticated").unauthorized("missing bearer token")
        })?;
        let header = decode_header(&token).map_err(|_| {
            AppError::with_code("ticketing.invalid_token").unauthorized("invalid token header")
        })?;

        let key = self
            .decoding_key(&header.alg, header.kid.as_deref())
            .await?;
        let mut validation = Validation::new(header.alg);
        if let Some(issuer) = &self.config.auth_issuer {
            validation.set_issuer(&[issuer]);
        }
        let data = decode::<Claims>(&token, &key, &validation).map_err(|_| {
            AppError::with_code("ticketing.invalid_token").unauthorized("invalid or expired token")
        })?;
        let claims = data.claims;
        let kind = if claims.kind.as_deref() == Some("guest") {
            TokenKind::Guest
        } else {
            TokenKind::Session
        };
        let subject = claims
            .sub
            .clone()
            .or_else(|| claims.phone.clone())
            .unwrap_or_else(|| "unknown".to_string());

        Ok(AuthContext {
            subject,
            org_id: claims.org_id,
            phone: claims.phone,
            national_id: claims.national_id.or(claims.passport_number),
            kind,
            anonymous: false,
        })
    }

    async fn decoding_key(
        &self,
        alg: &Algorithm,
        kid: Option<&str>,
    ) -> Result<DecodingKey, CodedError> {
        if *alg == Algorithm::HS256 {
            let secret = self.config.auth_jwt_hmac_secret.as_deref().ok_or_else(|| {
                AppError::with_code("ticketing.invalid_token")
                    .unauthorized("HMAC verification is not configured")
            })?;
            return Ok(DecodingKey::from_secret(secret.as_bytes()));
        }

        let jwks_url = self.config.auth_jwks_url.as_deref().ok_or_else(|| {
            AppError::with_code("ticketing.invalid_token")
                .unauthorized("JWKS verification is not configured")
        })?;
        let keys = self.get_jwks(jwks_url).await?;
        let jwk = keys
            .iter()
            .find(|key| {
                kid.map(|wanted| key.common.key_id.as_deref() == Some(wanted))
                    .unwrap_or(true)
            })
            .ok_or_else(|| {
                AppError::with_code("ticketing.invalid_token").unauthorized("unknown signing key")
            })?;
        DecodingKey::from_jwk(jwk).map_err(|_| {
            AppError::with_code("ticketing.invalid_token").unauthorized("invalid signing key")
        })
    }

    async fn get_jwks(&self, url: &str) -> Result<Vec<Jwk>, CodedError> {
        {
            let cached = self.jwks.read().await;
            if let Some(cache) = cached.as_ref() {
                if cache.fetched_at.elapsed() < Duration::from_secs(300) {
                    return Ok(cache.keys.clone());
                }
            }
        }

        let response = self.http.get(url).send().await.map_err(|_| {
            AppError::with_code("ticketing.auth_unavailable")
                .unavailable("cannot fetch signing keys")
        })?;
        if !response.status().is_success() {
            return Err(AppError::with_code("ticketing.auth_unavailable")
                .unavailable("signing key endpoint returned an error"));
        }
        let body: JwksResponse = response.json().await.map_err(|_| {
            AppError::with_code("ticketing.auth_unavailable").unavailable("invalid JWKS response")
        })?;

        let mut cached = self.jwks.write().await;
        *cached = Some(CachedJwks {
            fetched_at: Instant::now(),
            keys: body.keys.clone(),
        });
        Ok(body.keys)
    }
}

fn bearer_token(headers: &HeaderMap) -> Option<String> {
    let value = headers.get(header::AUTHORIZATION)?.to_str().ok()?;
    let token = value
        .strip_prefix("Bearer ")
        .or_else(|| value.strip_prefix("bearer "))?;
    Some(token.trim().to_string())
}
