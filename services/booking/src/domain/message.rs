use chrono::{SecondsFormat, Utc};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EventEnvelope {
    pub message_id: Uuid,
    pub event_type: String,
    pub version: i32,
    pub occurred_at: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub request_id: Option<Uuid>,
    pub aggregate_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub aggregate_version: Option<i64>,
    pub data: Value,
}

impl EventEnvelope {
    pub fn new(
        event_type: impl Into<String>,
        aggregate_id: impl Into<String>,
        aggregate_version: Option<i64>,
        request_id: Option<Uuid>,
        data: Value,
    ) -> Self {
        Self {
            message_id: Uuid::new_v4(),
            event_type: event_type.into(),
            version: 1,
            occurred_at: Utc::now().to_rfc3339_opts(SecondsFormat::Secs, true),
            request_id,
            aggregate_id: aggregate_id.into(),
            aggregate_version,
            data,
        }
    }
}
