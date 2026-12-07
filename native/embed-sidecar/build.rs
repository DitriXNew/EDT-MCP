// SPDX-License-Identifier: AGPL-3.0-or-later
fn main() {
    println!("cargo:rerun-if-env-changed=RCORE_SIDECAR_TEST_MODEL_DIR");
    println!("cargo:rustc-check-cfg=cfg(sidecar_test_model)");
    if std::env::var_os("RCORE_SIDECAR_TEST_MODEL_DIR").is_some() {
        println!("cargo:rustc-cfg=sidecar_test_model");
    }
}
