use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde::Serialize;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum AppError {
    #[error("invalid request: {0}")]
    Validation(String),
    #[error("unauthorized: {0}")]
    Unauthorized(String),
    #[error("forbidden: {0}")]
    Forbidden(String),
    #[error("not found: {0}")]
    NotFound(String),
    #[error("conflict: {0}")]
    Conflict(String),
    #[error("rate limited: {0}")]
    RateLimited(String),
    #[error("service unavailable: {0}")]
    Unavailable(String),
    #[error("internal error: {0}")]
    Internal(String),
}

#[derive(Debug, Clone, Serialize)]
pub struct ErrorEnvelope {
    pub code: String,
    pub message: String,
    pub request_id: String,
}

impl AppError {
    pub fn status(&self) -> StatusCode {
        match self {
            AppError::Validation(_) => StatusCode::BAD_REQUEST,
            AppError::Unauthorized(_) => StatusCode::UNAUTHORIZED,
            AppError::Forbidden(_) => StatusCode::FORBIDDEN,
            AppError::NotFound(_) => StatusCode::NOT_FOUND,
            AppError::Conflict(_) => StatusCode::CONFLICT,
            AppError::RateLimited(_) => StatusCode::TOO_MANY_REQUESTS,
            AppError::Unavailable(_) => StatusCode::SERVICE_UNAVAILABLE,
            AppError::Internal(_) => StatusCode::INTERNAL_SERVER_ERROR,
        }
    }

    pub fn code(&self) -> &'static str {
        match self {
            AppError::Validation(_) => "ticketing.invalid_request",
            AppError::Unauthorized(_) => "ticketing.unauthorized",
            AppError::Forbidden(_) => "ticketing.forbidden",
            AppError::NotFound(_) => "ticketing.not_found",
            AppError::Conflict(_) => "ticketing.conflict",
            AppError::RateLimited(_) => "ticketing.rate_limited",
            AppError::Unavailable(_) => "ticketing.unavailable",
            AppError::Internal(_) => "ticketing.internal_error",
        }
    }

    pub fn with_code(code: &str) -> AppErrorCodeBuilder {
        AppErrorCodeBuilder {
            code: code.to_string(),
        }
    }
}

pub struct AppErrorCodeBuilder {
    code: String,
}

impl AppErrorCodeBuilder {
    pub fn validation(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::Validation(message.into()),
            code: self.code,
        }
    }

    pub fn unauthorized(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::Unauthorized(message.into()),
            code: self.code,
        }
    }

    pub fn forbidden(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::Forbidden(message.into()),
            code: self.code,
        }
    }

    pub fn not_found(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::NotFound(message.into()),
            code: self.code,
        }
    }

    pub fn conflict(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::Conflict(message.into()),
            code: self.code,
        }
    }

    pub fn rate_limited(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::RateLimited(message.into()),
            code: self.code,
        }
    }

    pub fn unavailable(self, message: impl Into<String>) -> CodedError {
        CodedError {
            error: AppError::Unavailable(message.into()),
            code: self.code,
        }
    }
}

#[derive(Debug)]
pub struct CodedError {
    pub error: AppError,
    pub code: String,
}

impl CodedError {
    pub fn internal(message: impl Into<String>) -> Self {
        Self {
            error: AppError::Internal(message.into()),
            code: "ticketing.internal_error".to_string(),
        }
    }

    pub fn into_envelope(self, request_id: &str) -> (StatusCode, Json<ErrorEnvelope>) {
        let status = self.error.status();
        (
            status,
            Json(ErrorEnvelope {
                code: self.code,
                message: self.error.to_string(),
                request_id: request_id.to_string(),
            }),
        )
    }
}

impl From<CodedError> for Response {
    fn from(value: CodedError) -> Self {
        let (status, body) = value.into_envelope("");
        (status, body).into_response()
    }
}
