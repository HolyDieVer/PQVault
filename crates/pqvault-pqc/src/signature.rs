use crate::Error;
use ml_dsa::{Keypair, MlDsa65, Signature, SigningKey, VerifyingKey};
use rand::{RngCore, rngs::OsRng};
use zeroize::{Zeroize, Zeroizing};

pub const SIGNATURE_PUBLIC_KEY_BYTES: usize = 1952;
pub const SIGNATURE_BYTES: usize = 3309;
const MAX_MESSAGE_BYTES: usize = 1_048_576;

/// Secret seed and expanded signing-key storage are wiped by upstream zeroize.
pub struct MlDsaSigningKey {
    inner: SigningKey<MlDsa65>,
}

#[derive(Clone, Debug)]
pub struct MlDsaVerifyingKey {
    inner: VerifyingKey<MlDsa65>,
    bytes: [u8; SIGNATURE_PUBLIC_KEY_BYTES],
}

impl MlDsaSigningKey {
    pub fn generate() -> Result<Self, Error> {
        let mut seed = Zeroizing::new([0; 32]);
        OsRng
            .try_fill_bytes(&mut *seed)
            .map_err(|_| Error::Randomness)?;
        Self::from_seed(&*seed)
    }

    /// Only final-standard 32-byte secret seeds are accepted. Unsafe legacy
    /// expanded signing-key import is deliberately absent from this API.
    pub fn from_seed(seed: &[u8]) -> Result<Self, Error> {
        let seed = Zeroizing::new(<[u8; 32]>::try_from(seed).map_err(|_| Error::InvalidKey)?);
        let mut encoded: ml_dsa::Seed = (*seed).into();
        let inner = SigningKey::from_seed(&encoded);
        encoded.as_mut_slice().zeroize();
        Ok(Self { inner })
    }

    pub fn export_seed(&self) -> Zeroizing<[u8; 32]> {
        let mut seed = Zeroizing::new([0; 32]);
        seed.copy_from_slice(self.inner.as_seed().as_slice());
        seed
    }

    pub fn verifying_key(&self) -> MlDsaVerifyingKey {
        let inner = self.inner.verifying_key();
        let mut bytes = [0; SIGNATURE_PUBLIC_KEY_BYTES];
        bytes.copy_from_slice(inner.encode().as_slice());
        MlDsaVerifyingKey { inner, bytes }
    }

    /// FIPS204's standardized deterministic external/pure signing variant.
    /// Context is separate from the message and capped at the FIPS 255-byte limit.
    pub fn sign(&self, message: &[u8], context: &[u8]) -> Result<[u8; SIGNATURE_BYTES], Error> {
        sign_expanded(self.inner.expanded_key(), message, context)
    }
}

fn sign_expanded(
    key: &ml_dsa::ExpandedSigningKey<MlDsa65>,
    message: &[u8],
    context: &[u8],
) -> Result<[u8; SIGNATURE_BYTES], Error> {
    if message.len() > MAX_MESSAGE_BYTES || context.len() > 255 {
        return Err(Error::InvalidInput);
    }
    let signature = key
        .sign_deterministic(message, context)
        .map_err(|_| Error::InvalidInput)?;
    let mut bytes = [0; SIGNATURE_BYTES];
    bytes.copy_from_slice(signature.encode().as_slice());
    Ok(bytes)
}

impl MlDsaVerifyingKey {
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, Error> {
        let bytes =
            <[u8; SIGNATURE_PUBLIC_KEY_BYTES]>::try_from(bytes).map_err(|_| Error::InvalidKey)?;
        let encoded = bytes.as_slice().try_into().map_err(|_| Error::InvalidKey)?;
        let inner = VerifyingKey::decode(encoded);
        Ok(Self { inner, bytes })
    }

    pub fn as_bytes(&self) -> &[u8; SIGNATURE_PUBLIC_KEY_BYTES] {
        &self.bytes
    }

    pub fn verify(&self, message: &[u8], context: &[u8], signature: &[u8]) -> Result<(), Error> {
        if message.len() > MAX_MESSAGE_BYTES || context.len() > 255 {
            return Err(Error::InvalidInput);
        }
        let signature = Signature::try_from(signature).map_err(|_| Error::Authentication)?;
        if self.inner.verify_with_context(message, context, &signature) {
            Ok(())
        } else {
            Err(Error::Authentication)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::vector_tests::{hex, parse};

    #[test]
    #[allow(deprecated)] // Only trusted independent NIST fixtures use the legacy expanded format.
    fn nist_ml_dsa_65_keygen_25_cases() {
        let data = parse(include_str!("../tests/vectors/nist_ml_dsa_65_keygen.json"));
        for case in data["testGroups"][0]["tests"].as_array().unwrap() {
            let private = MlDsaSigningKey::from_seed(&hex(&case["input"]["seed"])).unwrap();
            assert_eq!(
                private.verifying_key().as_bytes().as_slice(),
                hex(&case["expected"]["pk"])
            );
            assert_eq!(
                private.inner.expanded_key().to_expanded().as_slice(),
                hex(&case["expected"]["sk"])
            );
        }
    }

    #[test]
    #[allow(deprecated)]
    fn nist_ml_dsa_65_external_pure_deterministic_signatures_15_cases() {
        let data = parse(include_str!("../tests/vectors/nist_ml_dsa_65_siggen.json"));
        for case in data["testGroups"][0]["tests"].as_array().unwrap() {
            let bytes = hex(&case["input"]["sk"]);
            let encoded = bytes.as_slice().try_into().unwrap();
            let expanded = ml_dsa::ExpandedSigningKey::<ml_dsa::MlDsa65>::from_expanded(encoded);
            let signature = sign_expanded(
                &expanded,
                &hex(&case["input"]["message"]),
                &hex(&case["input"]["context"]),
            )
            .unwrap();
            assert_eq!(signature.as_slice(), hex(&case["expected"]["signature"]));
        }
    }

    #[test]
    fn nist_ml_dsa_65_external_pure_verification_15_cases() {
        let data = parse(include_str!("../tests/vectors/nist_ml_dsa_65_sigver.json"));
        for case in data["testGroups"][0]["tests"].as_array().unwrap() {
            let key = MlDsaVerifyingKey::from_bytes(&hex(&case["input"]["pk"])).unwrap();
            let verified = key.verify(
                &hex(&case["input"]["message"]),
                &hex(&case["input"]["context"]),
                &hex(&case["input"]["signature"]),
            );
            assert_eq!(
                verified.is_ok(),
                case["expected"]["testPassed"].as_bool().unwrap()
            );
        }
    }
}
