// SPDX-License-Identifier: AGPL-3.0-or-later
//! Stable error codes for the JSON-lines protocol.
pub mod codes {
    pub const MODEL_LOAD_FAILED: &str = "model_load_failed";
    pub const NOT_CONFIGURED: &str = "not_configured";
    pub const TOKENIZE_FAILED: &str = "tokenize_failed";
    pub const EMBED_FAILED: &str = "embed_failed";
    pub const REQUEST_TOO_LARGE: &str = "request_too_large";
    pub const TEXT_TOO_LARGE: &str = "text_too_large";
    pub const INVALID_CONFIG: &str = "invalid_config";
    pub const UNKNOWN_METHOD: &str = "unknown_method";
    pub const BAD_PAYLOAD: &str = "bad_payload";
    pub const INTERNAL: &str = "internal";
}
