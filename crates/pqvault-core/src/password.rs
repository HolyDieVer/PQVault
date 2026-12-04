//! ASCII passwords sampled uniformly, conditioned on containing every selected type.

use rand::{RngCore, rngs::OsRng};
use thiserror::Error;
use zeroize::Zeroizing;

const ALPHABETS: [&[u8]; 4] = [
    b"abcdefghijklmnopqrstuvwxyz",
    b"ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    b"0123456789",
    b"!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~",
];

#[derive(Debug, Error, PartialEq, Eq)]
pub enum GenerationError {
    #[error("password length must be between 1 and 30")]
    InvalidLength,
    #[error("select at least one character type")]
    NoTypes,
    #[error("unknown character type")]
    InvalidTypes,
    #[error("length must cover every selected character type")]
    TooShort,
    #[error("operating system randomness is unavailable")]
    Randomness,
}

/// Bits 0..3 select lowercase, uppercase, digits, and ASCII punctuation.
/// No seed/fallback is accepted. Temporary random/password buffers zeroize on drop.
pub fn generate_password(length: usize, types: u8) -> Result<Zeroizing<Vec<u8>>, GenerationError> {
    generate_with_rng(length, types, &mut OsRng)
}

fn generate_with_rng(
    length: usize,
    types: u8,
    rng: &mut impl RngCore,
) -> Result<Zeroizing<Vec<u8>>, GenerationError> {
    if !(1..=30).contains(&length) {
        return Err(GenerationError::InvalidLength);
    }
    if types == 0 {
        return Err(GenerationError::NoTypes);
    }
    if types & !15 != 0 {
        return Err(GenerationError::InvalidTypes);
    }
    if length < types.count_ones() as usize {
        return Err(GenerationError::TooShort);
    }
    let alphabet: Vec<(u8, u8)> = ALPHABETS
        .iter()
        .enumerate()
        .filter(|(index, _)| types & (1 << index) != 0)
        .flat_map(|(index, alphabet)| alphabet.iter().map(move |byte| (*byte, 1 << index)))
        .collect();
    let mut password = Zeroizing::new(vec![0; length]);
    // Whole-candidate rejection preserves uniformity over all valid passwords.
    // Bound pathological RNG behaviour; failure never substitutes a weaker RNG.
    for _ in 0..1024 {
        let mut represented = 0;
        for byte in password.iter_mut() {
            let (character, kind) = alphabet[uniform_index(rng, alphabet.len())?];
            *byte = character;
            represented |= kind;
        }
        if represented == types {
            return Ok(password);
        }
    }
    Err(GenerationError::Randomness)
}

fn uniform_index(rng: &mut impl RngCore, bound: usize) -> Result<usize, GenerationError> {
    debug_assert!((1..=94).contains(&bound));
    let limit = 256 - 256 % bound;
    let mut random = Zeroizing::new([0_u8; 1]);
    for _ in 0..128 {
        rng.try_fill_bytes(&mut *random)
            .map_err(|_| GenerationError::Randomness)?;
        let value = usize::from(random[0]);
        if value < limit {
            return Ok(value % bound);
        }
    }
    Err(GenerationError::Randomness)
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Cycle(u8);
    impl RngCore for Cycle {
        fn next_u32(&mut self) -> u32 {
            unreachable!()
        }
        fn next_u64(&mut self) -> u64 {
            unreachable!()
        }
        fn fill_bytes(&mut self, _: &mut [u8]) {
            unreachable!()
        }
        fn try_fill_bytes(&mut self, bytes: &mut [u8]) -> Result<(), rand::Error> {
            for byte in bytes {
                *byte = self.0;
                self.0 = self.0.wrapping_add(1);
            }
            Ok(())
        }
    }

    #[test]
    fn rejected_tail_does_not_bias_digits_or_full_alphabet() {
        for bound in [10, 26, 32, 94] {
            let mut rng = Cycle(255); // Start in the rejected tail.
            let mut counts = vec![0; bound];
            for _ in 0..(256 / bound) * bound {
                counts[uniform_index(&mut rng, bound).unwrap()] += 1;
            }
            assert!(counts.iter().all(|count| *count == 256 / bound));
        }
    }

    struct Failed;
    impl RngCore for Failed {
        fn next_u32(&mut self) -> u32 {
            unreachable!()
        }
        fn next_u64(&mut self) -> u64 {
            unreachable!()
        }
        fn fill_bytes(&mut self, _: &mut [u8]) {
            unreachable!()
        }
        fn try_fill_bytes(&mut self, _: &mut [u8]) -> Result<(), rand::Error> {
            Err(rand::Error::new(std::io::Error::other(
                "synthetic RNG failure",
            )))
        }
    }

    #[test]
    fn rng_failure_fails_closed() {
        assert!(matches!(
            generate_with_rng(30, 15, &mut Failed),
            Err(GenerationError::Randomness)
        ));
    }
}
