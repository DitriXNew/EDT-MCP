// SPDX-License-Identifier: AGPL-3.0-or-later
fn main() {
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("linux")
        && std::env::var_os("CARGO_FEATURE_SIDECAR_MODEL").is_some()
    {
        // The packaged ORT library is adjacent to the executable (including tests).
        println!("cargo:rustc-link-arg=-Wl,--enable-new-dtags,-rpath,$ORIGIN");
    }
    println!("cargo:rerun-if-env-changed=RCORE_SIDECAR_TEST_MODEL_DIR");
    println!("cargo:rustc-check-cfg=cfg(sidecar_test_model)");
    if std::env::var_os("RCORE_SIDECAR_TEST_MODEL_DIR").is_some() {
        println!("cargo:rustc-cfg=sidecar_test_model");
    }
}
