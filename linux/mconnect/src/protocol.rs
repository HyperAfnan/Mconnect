use serde::{Deserialize, Serialize};
use uuid::Uuid;

pub const CURRENT_PROTOCOL_VERSION: u32 = 2;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WireMessage {
    #[serde(rename = "type")]
    pub msg_type: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub payload: Option<serde_json::Value>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HelloPayload {
    pub protocol_version: u32,
    pub device_id: String,
    pub client_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WelcomePayload {
    pub protocol_version: u32,
    pub daemon_id: Uuid,
    pub hostname: String,
    pub capabilities: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AuthErrorPayload {
    pub code: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairRequestPayload {
    pub pairing_token: String,
    pub device_id: String,
    pub device_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairResponsePayload {
    pub status: String,
    pub cert_fingerprint_sha256: String,
}

#[allow(dead_code)]
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CommandPayload {
    pub action: String,
    #[serde(default)]
    pub params: serde_json::Value,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CommandResultPayload {
    pub success: bool,
    pub action: String,
    pub message: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub data: Option<serde_json::Value>,
}

impl WireMessage {
    pub fn welcome(daemon_id: Uuid, hostname: &str, capabilities: Vec<&str>) -> Self {
        let payload = WelcomePayload {
            protocol_version: CURRENT_PROTOCOL_VERSION,
            daemon_id,
            hostname: hostname.to_string(),
            capabilities: capabilities.into_iter().map(String::from).collect(),
        };
        Self {
            msg_type: "welcome".to_string(),
            id: None,
            payload: Some(serde_json::to_value(payload).unwrap()),
        }
    }

    pub fn auth_error(code: &str, message: &str) -> Self {
        let payload = AuthErrorPayload {
            code: code.to_string(),
            message: message.to_string(),
        };
        Self {
            msg_type: "auth_error".to_string(),
            id: None,
            payload: Some(serde_json::to_value(payload).unwrap()),
        }
    }

    pub fn pong(id: Option<String>) -> Self {
        Self {
            msg_type: "pong".to_string(),
            id,
            payload: None,
        }
    }

    pub fn pair_response(id: Option<String>, status: &str, cert_fingerprint_sha256: &str) -> Self {
        let payload = PairResponsePayload {
            status: status.to_string(),
            cert_fingerprint_sha256: cert_fingerprint_sha256.to_string(),
        };
        Self {
            msg_type: "pair_response".to_string(),
            id,
            payload: Some(serde_json::to_value(payload).unwrap()),
        }
    }

    #[cfg(test)]
    pub fn command_result(id: Option<String>, action: &str, success: bool, message: &str) -> Self {
        Self::command_result_with_data(id, action, success, message, None)
    }

    pub fn command_result_with_data(
        id: Option<String>,
        action: &str,
        success: bool,
        message: &str,
        data: Option<serde_json::Value>,
    ) -> Self {
        let payload = CommandResultPayload {
            success,
            action: action.to_string(),
            message: message.to_string(),
            data,
        };
        Self {
            msg_type: "result".to_string(),
            id,
            payload: Some(serde_json::to_value(payload).unwrap()),
        }
    }

    pub fn event(event_type: &str, data: serde_json::Value) -> Self {
        Self {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(serde_json::json!({
                "event_type": event_type,
                "data": data,
            })),
        }
    }
}
