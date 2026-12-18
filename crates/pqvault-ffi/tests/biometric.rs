//! The former biometric model path is replaced by owner-package authorization.
mod common;

use common::{PASSWORD, key, package};
use pqvault_ffi::{Error, SessionStore};

#[test]
fn old_password_and_biometric_files_cannot_authorize_a_main_session() {
    let mut store = SessionStore::default();
    let owner = key(&mut store);
    let current = store.create(owner).unwrap();
    let before = store.snapshot(current).unwrap();
    for legacy in [
        vec![0; 96],
        vec![0; 204],
        {
            let mut file = store.save(current).unwrap();
            file[8..10].copy_from_slice(&1u16.to_le_bytes());
            file
        },
        package().to_vec(),
    ] {
        let owner = store.pqc_unlock_keys(package(), PASSWORD).unwrap();
        assert!(store.unlock(&legacy, owner).is_err());
        assert!(matches!(
            store.pqc_key_fingerprints(owner),
            Err(Error::Locked)
        ));
        assert_eq!(store.snapshot(current).unwrap(), before);
    }
    store.close(current).unwrap();
    assert!(matches!(store.snapshot(current), Err(Error::Locked)));
}
