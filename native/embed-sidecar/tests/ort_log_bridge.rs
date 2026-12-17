// SPDX-License-Identifier: AGPL-3.0-or-later
//! ORT log bridge tests. A separate binary, so no other test touches the ort API first.
#![cfg(feature = "sidecar-model")]
#[path = "../src/ort_log.rs"]
mod ort_log;
use ort::sys::OrtLoggingLevel;
use ort_log::*;
use std::io;
use std::sync::{Arc, Mutex};

// "\u{041e}\u{0448}\u{0438}\u{0431}\u{043a}\u{0430}" in code page 1251.
const CP1251_ERROR: &[u8] = b"\xCE\xF8\xE8\xE1\xEA\xE0";

#[derive(Clone, Default)]
struct Sink(Arc<Mutex<Vec<u8>>>);
impl io::Write for Sink {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.0.lock().unwrap().extend_from_slice(buf);
        Ok(buf.len())
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn captured(run: impl FnOnce()) -> String {
    let sink = Sink::default();
    let writer = sink.clone();
    let subscriber = tracing_subscriber::fmt()
        .with_writer(move || writer.clone())
        .with_ansi(false)
        .with_max_level(tracing_subscriber::filter::LevelFilter::WARN)
        .finish();
    tracing::subscriber::with_default(subscriber, run);
    let bytes = sink.0.lock().unwrap().clone();
    String::from_utf8(bytes).unwrap()
}

#[test]
fn utf8_message_is_kept_verbatim() {
    let text = "LoadLibrary \u{043e}\u{0448}\u{0438}\u{0431}\u{043a}\u{0430}";
    assert_eq!(decode(text.as_bytes()), text);
}

#[test]
fn invalid_bytes_stay_recognisable() {
    assert_eq!(escape_invalid(b"error 126: \xCE\xF8 ok"), "error 126: \\xCE\\xF8 ok");
}

#[cfg(windows)]
#[test]
fn ansi_code_page_message_is_decoded() {
    assert_eq!(
        decode_code_page(CP1251_ERROR, 1251).as_deref(),
        Some("\u{041e}\u{0448}\u{0438}\u{0431}\u{043a}\u{0430}")
    );
    // A lone lead byte is invalid in code page 932, so the strict decode refuses it.
    assert_eq!(decode_code_page(b"\x81", 932), None);
}

#[test]
fn non_utf8_error_reaches_the_log_with_its_text() {
    let mut message = b"LoadLibrary failed with error 126 \"".to_vec();
    message.extend_from_slice(CP1251_ERROR);
    message.extend_from_slice(b"\"\0");
    let out = captured(|| unsafe {
        log_raw(
            std::ptr::null_mut(),
            OrtLoggingLevel::ORT_LOGGING_LEVEL_ERROR,
            c"cat".as_ptr(),
            c"id".as_ptr(),
            c"loc".as_ptr(),
            message.as_ptr().cast(),
        )
    });
    assert!(out.contains("ERROR ort::logging: LoadLibrary failed with error 126 \""), "{out}");
    assert!(!out.contains("<decode error>"), "{out}");
    assert!(out.trim_end().len() > out.find('"').unwrap() + 1, "{out}");
}

#[test]
fn info_is_filtered_and_null_pointers_do_not_unwind() {
    let out = captured(|| unsafe {
        log_raw(
            std::ptr::null_mut(),
            OrtLoggingLevel::ORT_LOGGING_LEVEL_INFO,
            std::ptr::null(),
            std::ptr::null(),
            std::ptr::null(),
            c"hidden".as_ptr(),
        );
        log_raw(
            std::ptr::null_mut(),
            OrtLoggingLevel::ORT_LOGGING_LEVEL_WARNING,
            std::ptr::null(),
            std::ptr::null(),
            std::ptr::null(),
            std::ptr::null(),
        );
    });
    assert!(!out.contains("hidden"), "{out}");
    assert!(out.contains("WARN ort::logging"), "{out}");
}

#[test]
fn installed_api_routes_env_creation_through_the_bridge() {
    assert!(install(), "ort API was initialised before the bridge");
    let api = ort::api();
    assert_eq!(api.CreateEnvWithCustomLogger as *const () as usize, create_env as *const () as usize);
    assert_eq!(
        api.CreateEnvWithCustomLoggerAndGlobalThreadPools as *const () as usize,
        create_env_with_pools as *const () as usize
    );
    // The forwarded call creates a real environment.
    assert!(ort::environment::Environment::current().is_ok());
}
