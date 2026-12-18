use std::sync::OnceLock;

use pqvault_ffi::SessionStore;
use pqvault_format::{KdfParams, OwnerKeys};

pub const PASSWORD: &[u8] = b"synthetic-owner-package";

pub fn package() -> &'static [u8] {
    static PACKAGE: OnceLock<Vec<u8>> = OnceLock::new();
    PACKAGE.get_or_init(|| {
        OwnerKeys::generate()
            .unwrap()
            .seal_package(
                PASSWORD,
                KdfParams {
                    memory_kib: 8192,
                    iterations: 1,
                    parallelism: 1,
                },
            )
            .unwrap()
    })
}

pub fn key(sessions: &mut SessionStore) -> i64 {
    sessions.pqc_unlock_keys(package(), PASSWORD).unwrap()
}
