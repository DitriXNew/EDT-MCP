// SPDX-License-Identifier: AGPL-3.0-or-later
//! Minimal DXGI/D3D12 bindings; only the stable COM methods used for enumeration.
use super::Adapter;
use std::{ffi::c_void, ptr::null_mut};

#[repr(C)]
struct Guid(u32, u16, u16, [u8; 8]);
const FACTORY1: Guid = Guid(
    0x770aae78,
    0xf26f,
    0x4dba,
    [0xa8, 0x29, 0x25, 0x3c, 0x83, 0xd1, 0xb3, 0x87],
);
const DEVICE: Guid = Guid(
    0x189819f1,
    0x1db6,
    0x4b57,
    [0xbe, 0x54, 0x18, 0x21, 0x33, 0x9b, 0x85, 0xf7],
);
#[repr(C)]
struct Desc {
    name: [u16; 128],
    vendor: u32,
    device: u32,
    subsystem: u32,
    revision: u32,
    dedicated: usize,
    dedicated_system: usize,
    shared: usize,
    luid: [u32; 2],
    flags: u32,
}
#[link(name = "dxgi")]
extern "system" {
    fn CreateDXGIFactory1(iid: &Guid, output: *mut *mut c_void) -> i32;
}
#[link(name = "d3d12")]
extern "system" {
    fn D3D12CreateDevice(
        adapter: *mut c_void,
        level: u32,
        iid: &Guid,
        output: *mut *mut c_void,
    ) -> i32;
}
struct Com(*mut c_void);
impl Com {
    unsafe fn method(&self, index: usize) -> *const c_void {
        *(*self.0.cast::<*const *const c_void>()).add(index)
    }
}
impl Drop for Com {
    fn drop(&mut self) {
        unsafe {
            let release: extern "system" fn(*mut c_void) -> u32 =
                std::mem::transmute(self.method(2));
            release(self.0);
        }
    }
}

pub(super) fn adapters() -> Vec<Adapter> {
    unsafe {
        let mut factory = null_mut();
        if CreateDXGIFactory1(&FACTORY1, &mut factory) < 0 || factory.is_null() {
            return vec![];
        }
        let factory = Com(factory);
        // IDXGIFactory1::EnumAdapters1; indices match ORT DirectML device_id.
        let enumerate: extern "system" fn(*mut c_void, u32, *mut *mut c_void) -> i32 =
            std::mem::transmute(factory.method(12));
        let mut result = Vec::new();
        for index in 0..128 {
            let mut adapter = null_mut();
            if enumerate(factory.0, index, &mut adapter) < 0 || adapter.is_null() {
                break;
            }
            let adapter = Com(adapter);
            // IDXGIAdapter1::GetDesc1.
            let describe: extern "system" fn(*mut c_void, *mut Desc) -> i32 =
                std::mem::transmute(adapter.method(10));
            let mut desc: Desc = std::mem::zeroed();
            if describe(adapter.0, &mut desc) < 0 {
                continue;
            }
            let software = desc.flags & 2 != 0;
            let name = String::from_utf16_lossy(
                &desc.name[..desc.name.iter().position(|&n| n == 0).unwrap_or(128)],
            );
            let d3d12 = !software && D3D12CreateDevice(adapter.0, 0xb000, &DEVICE, null_mut()) >= 0;
            result.push(Adapter {
                index: index as i32,
                name,
                vram: desc.dedicated as u64,
                software,
                d3d12,
            });
        }
        result
    }
}
