// SPDX-License-Identifier: AGPL-3.0-or-later
//! ONNX Runtime log bridge that keeps non-UTF-8 messages.
//!
//! ort's own logger maps any message that is not UTF-8 to "<decode error>", and
//! its public custom logger only receives `&str`. We install a copy of the C API
//! (`ort::set_api`) whose two env constructors substitute our callback, which
//! receives the raw bytes and forwards them to `tracing` under ort's target.
use ort::sys::{OrtApi, OrtEnv, OrtLoggingFunction, OrtLoggingLevel, OrtStatusPtr, OrtThreadingOptions};
use std::ffi::{c_char, c_void, CStr};
use std::sync::OnceLock;

pub(crate) const TARGET: &str = "ort::logging";

struct Originals {
    create: unsafe extern "system" fn(
        OrtLoggingFunction,
        *mut c_void,
        OrtLoggingLevel,
        *const c_char,
        *mut *mut OrtEnv,
    ) -> OrtStatusPtr,
    create_with_pools: unsafe extern "system" fn(
        OrtLoggingFunction,
        *mut c_void,
        OrtLoggingLevel,
        *const c_char,
        *const OrtThreadingOptions,
        *mut *mut OrtEnv,
    ) -> OrtStatusPtr,
}

static ORIGINALS: OnceLock<Originals> = OnceLock::new();

/// Installs the bridge. Must run before any other ort call; returns false when
/// ort already initialised its API (the bridge is then not active).
pub(crate) fn install() -> bool {
    let base = unsafe { ort::sys::OrtGetApiBase() };
    if base.is_null() {
        return false;
    }
    let api = unsafe { ((*base).GetApi)(ort::sys::ORT_API_VERSION) };
    if api.is_null() {
        return false;
    }
    let mut copy: OrtApi = unsafe { (*api).clone() };
    let _ = ORIGINALS.set(Originals {
        create: copy.CreateEnvWithCustomLogger,
        create_with_pools: copy.CreateEnvWithCustomLoggerAndGlobalThreadPools,
    });
    copy.CreateEnvWithCustomLogger = create_env;
    copy.CreateEnvWithCustomLoggerAndGlobalThreadPools = create_env_with_pools;
    ort::set_api(copy)
}

// ORT filters below WARNING itself; the tracing subscriber keeps its own WARN filter.
fn level(requested: OrtLoggingLevel) -> OrtLoggingLevel {
    if (requested as i32) < (OrtLoggingLevel::ORT_LOGGING_LEVEL_WARNING as i32) {
        OrtLoggingLevel::ORT_LOGGING_LEVEL_WARNING
    } else {
        requested
    }
}

pub(crate) unsafe extern "system" fn create_env(
    _logger: OrtLoggingFunction,
    _param: *mut c_void,
    severity: OrtLoggingLevel,
    logid: *const c_char,
    out: *mut *mut OrtEnv,
) -> OrtStatusPtr {
    let real = ORIGINALS.get().expect("installed before use").create;
    unsafe { real(log_raw, std::ptr::null_mut(), level(severity), logid, out) }
}

pub(crate) unsafe extern "system" fn create_env_with_pools(
    _logger: OrtLoggingFunction,
    _param: *mut c_void,
    severity: OrtLoggingLevel,
    logid: *const c_char,
    pools: *const OrtThreadingOptions,
    out: *mut *mut OrtEnv,
) -> OrtStatusPtr {
    let real = ORIGINALS.get().expect("installed before use").create_with_pools;
    unsafe { real(log_raw, std::ptr::null_mut(), level(severity), logid, pools, out) }
}

/// The ORT logging callback. Never unwinds into C.
pub(crate) unsafe extern "system" fn log_raw(
    _param: *mut c_void,
    severity: OrtLoggingLevel,
    _category: *const c_char,
    _logid: *const c_char,
    _code_location: *const c_char,
    message: *const c_char,
) {
    let _ = std::panic::catch_unwind(|| {
        let bytes: &[u8] = if message.is_null() {
            b""
        } else {
            unsafe { CStr::from_ptr(message) }.to_bytes()
        };
        emit(severity, &decode(bytes));
    });
}

fn emit(severity: OrtLoggingLevel, text: &str) {
    match severity {
        OrtLoggingLevel::ORT_LOGGING_LEVEL_VERBOSE => tracing::trace!(target: TARGET, "{text}"),
        OrtLoggingLevel::ORT_LOGGING_LEVEL_INFO => tracing::info!(target: TARGET, "{text}"),
        OrtLoggingLevel::ORT_LOGGING_LEVEL_WARNING => tracing::warn!(target: TARGET, "{text}"),
        OrtLoggingLevel::ORT_LOGGING_LEVEL_ERROR => tracing::error!(target: TARGET, "{text}"),
        OrtLoggingLevel::ORT_LOGGING_LEVEL_FATAL => {
            tracing::error!(target: TARGET, "(FATAL): {text}")
        }
    }
}

/// UTF-8 first, then the active ANSI code page on Windows, else lossy with
/// invalid bytes shown as `\xNN`.
pub(crate) fn decode(bytes: &[u8]) -> String {
    if let Ok(text) = std::str::from_utf8(bytes) {
        return text.to_owned();
    }
    #[cfg(windows)]
    if let Some(text) = decode_code_page(bytes, CP_ACP) {
        return text;
    }
    escape_invalid(bytes)
}

pub(crate) fn escape_invalid(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for chunk in bytes.utf8_chunks() {
        out.push_str(chunk.valid());
        for b in chunk.invalid() {
            out.push_str(&format!("\\x{b:02X}"));
        }
    }
    out
}

#[cfg(windows)]
const CP_ACP: u32 = 0;
#[cfg(windows)]
const MB_ERR_INVALID_CHARS: u32 = 0x8;

#[cfg(windows)]
#[link(name = "kernel32")]
extern "system" {
    fn MultiByteToWideChar(
        code_page: u32,
        flags: u32,
        source: *const u8,
        source_len: i32,
        target: *mut u16,
        target_len: i32,
    ) -> i32;
}

/// Strict decode in a Windows code page; None when a byte is undefined there.
#[cfg(windows)]
pub(crate) fn decode_code_page(bytes: &[u8], code_page: u32) -> Option<String> {
    if bytes.is_empty() {
        return Some(String::new());
    }
    let len = i32::try_from(bytes.len()).ok()?;
    let flags = MB_ERR_INVALID_CHARS;
    let needed = unsafe {
        MultiByteToWideChar(code_page, flags, bytes.as_ptr(), len, std::ptr::null_mut(), 0)
    };
    if needed <= 0 {
        return None;
    }
    let mut wide = vec![0u16; needed as usize];
    let written = unsafe {
        MultiByteToWideChar(code_page, flags, bytes.as_ptr(), len, wide.as_mut_ptr(), needed)
    };
    if written <= 0 {
        return None;
    }
    wide.truncate(written as usize);
    String::from_utf16(&wide).ok()
}
