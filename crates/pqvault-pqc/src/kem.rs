use crate::{Error, SharedSecret};
use ml_kem::{Decapsulate, KeyExport, MlKem768};
use rand::{RngCore, rngs::OsRng};
use zeroize::{Zeroize, Zeroizing};

pub const KEM_PUBLIC_KEY_BYTES: usize = 1184;
pub const KEM_CIPHERTEXT_BYTES: usize = 1088;

/// Opaque ML-KEM-768 private key. Only the preferred 64-byte seed is importable.
/// The dependency's `zeroize` feature erases its private polynomial/seed storage.
pub struct KemPrivateKey {
    inner: ml_kem::DecapsulationKey<MlKem768>,
}

#[derive(Clone, Debug)]
pub struct KemPublicKey {
    inner: ml_kem::EncapsulationKey<MlKem768>,
    bytes: [u8; KEM_PUBLIC_KEY_BYTES],
}

impl KemPrivateKey {
    pub fn generate() -> Result<Self, Error> {
        let mut seed = Zeroizing::new([0u8; 64]);
        OsRng
            .try_fill_bytes(&mut *seed)
            .map_err(|_| Error::Randomness)?;
        Self::from_seed(&*seed)
    }

    /// Import a secret, uniformly generated `d || z` seed. A 64-byte seed has no
    /// invalid bit pattern; this validates its length, not its entropy/provenance.
    pub fn from_seed(seed: &[u8]) -> Result<Self, Error> {
        let seed = Zeroizing::new(<[u8; 64]>::try_from(seed).map_err(|_| Error::InvalidKey)?);
        Ok(Self {
            inner: ml_kem::DecapsulationKey::from_seed((*seed).into()),
        })
    }

    pub fn export_seed(&self) -> Result<Zeroizing<[u8; 64]>, Error> {
        let mut encoded = self.inner.to_seed().ok_or(Error::InvalidKey)?;
        let mut seed = Zeroizing::new([0; 64]);
        seed.copy_from_slice(encoded.as_slice());
        encoded.as_mut_slice().zeroize();
        Ok(seed)
    }

    pub fn public_key(&self) -> KemPublicKey {
        let inner = self.inner.encapsulation_key().clone();
        let mut bytes = [0; KEM_PUBLIC_KEY_BYTES];
        bytes.copy_from_slice(inner.to_bytes().as_slice());
        KemPublicKey { inner, bytes }
    }

    /// Correct-length invalid ciphertexts return a distinct implicit-rejection
    /// secret as required by FIPS203. The wrapping AEAD detects failure later.
    pub fn decapsulate(&self, ciphertext: &[u8]) -> Result<SharedSecret, Error> {
        let encoded = ciphertext.try_into().map_err(|_| Error::InvalidInput)?;
        let mut shared = self.inner.decapsulate(encoded);
        let result = SharedSecret::from_bytes(shared.as_slice());
        shared.as_mut_slice().zeroize();
        result
    }
}

impl KemPublicKey {
    /// Includes the final FIPS203 public-key modulus validation.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, Error> {
        let bytes = <[u8; KEM_PUBLIC_KEY_BYTES]>::try_from(bytes).map_err(|_| Error::InvalidKey)?;
        let encoded = bytes.as_slice().try_into().map_err(|_| Error::InvalidKey)?;
        let inner = ml_kem::EncapsulationKey::new(encoded).map_err(|_| Error::InvalidKey)?;
        Ok(Self { inner, bytes })
    }

    pub fn as_bytes(&self) -> &[u8; KEM_PUBLIC_KEY_BYTES] {
        &self.bytes
    }

    pub fn encapsulate(&self) -> Result<([u8; KEM_CIPHERTEXT_BYTES], SharedSecret), Error> {
        let mut randomness = Zeroizing::new([0; 32]);
        OsRng
            .try_fill_bytes(&mut *randomness)
            .map_err(|_| Error::Randomness)?;
        Ok(self.encapsulate_with_randomness(&randomness))
    }

    // Kept private: callers cannot accidentally reuse deterministic randomness.
    fn encapsulate_with_randomness(
        &self,
        randomness: &[u8; 32],
    ) -> ([u8; KEM_CIPHERTEXT_BYTES], SharedSecret) {
        let mut m: ml_kem::B32 = (*randomness).into();
        let (encoded, mut shared) = self.inner.encapsulate_deterministic(&m);
        m.as_mut_slice().zeroize();
        let mut ciphertext = [0; KEM_CIPHERTEXT_BYTES];
        ciphertext.copy_from_slice(encoded.as_slice());
        let mut secret = Zeroizing::new([0; 32]);
        secret.copy_from_slice(shared.as_slice());
        shared.as_mut_slice().zeroize();
        (ciphertext, SharedSecret(secret))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::vector_tests::{hex, parse};

    #[test]
    #[allow(deprecated)] // The NIST FIPS203 vector format contains expanded private keys.
    fn nist_ml_kem_768_keygen_25_cases() {
        use ml_kem::ExpandedKeyEncoding;
        let data = parse(include_str!("../tests/vectors/nist_ml_kem_768_keygen.json"));
        for case in data["testGroups"][0]["tests"].as_array().unwrap() {
            let mut seed = hex(&case["input"]["d"]);
            seed.extend(hex(&case["input"]["z"]));
            let private = KemPrivateKey::from_seed(&seed).unwrap();
            assert_eq!(
                private.public_key().as_bytes().as_slice(),
                hex(&case["expected"]["ek"])
            );
            let expanded = private.inner.to_expanded_bytes();
            assert_eq!(expanded.as_slice(), hex(&case["expected"]["dk"]));
        }
    }

    #[test]
    #[allow(deprecated)]
    fn nist_ml_kem_768_encapsulation_decapsulation_and_key_checks_55_cases() {
        let data = parse(include_str!(
            "../tests/vectors/nist_ml_kem_768_encapdecap.json"
        ));
        for group in data["testGroups"].as_array().unwrap() {
            for case in group["tests"].as_array().unwrap() {
                match group["function"].as_str().unwrap() {
                    "encapsulation" => {
                        let public = KemPublicKey::from_bytes(&hex(&case["input"]["ek"])).unwrap();
                        let randomness: [u8; 32] = hex(&case["input"]["m"]).try_into().unwrap();
                        let (ciphertext, secret) = public.encapsulate_with_randomness(&randomness);
                        assert_eq!(ciphertext.as_slice(), hex(&case["expected"]["c"]));
                        assert_eq!(secret.as_bytes().as_slice(), hex(&case["expected"]["k"]));
                    }
                    "decapsulation" => {
                        let bytes = hex(&case["input"]["dk"]);
                        let encoded = bytes.as_slice().try_into().unwrap();
                        let inner =
                            ml_kem::DecapsulationKey::<ml_kem::MlKem768>::from_expanded(encoded)
                                .unwrap();
                        let private = KemPrivateKey { inner };
                        let secret = private.decapsulate(&hex(&case["input"]["c"])).unwrap();
                        assert_eq!(secret.as_bytes().as_slice(), hex(&case["expected"]["k"]));
                    }
                    "encapsulationKeyCheck" => {
                        assert_eq!(
                            KemPublicKey::from_bytes(&hex(&case["input"]["ek"])).is_ok(),
                            case["expected"]["testPassed"].as_bool().unwrap()
                        );
                    }
                    "decapsulationKeyCheck" => {
                        let bytes = hex(&case["input"]["dk"]);
                        let encoded = bytes.as_slice().try_into().unwrap();
                        assert_eq!(
                            ml_kem::DecapsulationKey::<ml_kem::MlKem768>::from_expanded(encoded)
                                .is_ok(),
                            case["expected"]["testPassed"].as_bool().unwrap()
                        );
                    }
                    other => panic!("unexpected NIST function: {other}"),
                }
            }
        }
    }
}
