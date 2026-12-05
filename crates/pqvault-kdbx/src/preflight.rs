//! A cheap unauthenticated header/resource check, never an authenticity verdict.
use crate::{Error, MAX_FILE_BYTES};
use keepass::config::DatabaseVersion;
use std::collections::HashMap;

const MAX_HEADER: usize = 65_536;

fn take<'a>(bytes: &'a [u8], pos: &mut usize, len: usize) -> Result<&'a [u8], Error> {
    let end = pos.checked_add(len).ok_or(Error::InvalidHeader)?;
    let result = bytes.get(*pos..end).ok_or(Error::InvalidHeader)?;
    *pos = end;
    Ok(result)
}
fn u32_value(bytes: &[u8]) -> Result<u32, Error> {
    Ok(u32::from_le_bytes(
        bytes.try_into().map_err(|_| Error::InvalidHeader)?,
    ))
}
fn u64_value(bytes: &[u8]) -> Result<u64, Error> {
    Ok(u64::from_le_bytes(
        bytes.try_into().map_err(|_| Error::InvalidHeader)?,
    ))
}

pub(super) fn validate(bytes: &[u8]) -> Result<(), Error> {
    if bytes.len() > MAX_FILE_BYTES {
        return Err(Error::ResourceLimit);
    }
    let version = DatabaseVersion::parse(bytes).map_err(|_| Error::InvalidHeader)?;
    let major = match version {
        DatabaseVersion::KDB3(1) => 3,
        DatabaseVersion::KDB4(0 | 1) => 4,
        _ => return Err(Error::Unsupported),
    };
    let mut pos = 12;
    let mut seen = [false; 13];
    loop {
        let (id, value) = header_field(bytes, &mut pos, major, &mut seen)?;
        if id == 0 {
            if value != [13, 10, 13, 10] && !(major == 4 && value.is_empty()) {
                return Err(Error::InvalidHeader);
            }
            break;
        }
        validate_header_field(id, value, major)?;
    }
    let required: &[usize] = if major == 3 {
        &[2, 3, 4, 5, 6, 7, 8, 9, 10]
    } else {
        &[2, 3, 4, 7, 11]
    };
    if required.iter().any(|&id| !seen[id]) {
        return Err(Error::InvalidHeader);
    }
    Ok(())
}

fn header_field<'a>(
    bytes: &'a [u8],
    pos: &mut usize,
    major: u8,
    seen: &mut [bool; 13],
) -> Result<(usize, &'a [u8]), Error> {
    if *pos > MAX_HEADER {
        return Err(Error::ResourceLimit);
    }
    let id = take(bytes, pos, 1)?[0] as usize;
    if id > 12 || seen[id] {
        return Err(Error::InvalidHeader);
    }
    seen[id] = true;
    let len = if major == 3 {
        u16::from_le_bytes(
            take(bytes, pos, 2)?
                .try_into()
                .map_err(|_| Error::InvalidHeader)?,
        ) as usize
    } else {
        u32_value(take(bytes, pos, 4)?)? as usize
    };
    if len > MAX_HEADER || pos.checked_add(len).is_none_or(|p| p > MAX_HEADER) {
        return Err(Error::ResourceLimit);
    }
    Ok((id, take(bytes, pos, len)?))
}

fn validate_header_field(id: usize, value: &[u8], major: u8) -> Result<(), Error> {
    match (id, major) {
        (2, _) => {
            if value.len() != 16 {
                return Err(Error::InvalidHeader);
            }
            // AES256 only in the tested exchange profile; no untested fallback.
            if value
                != [
                    0x31, 0xc1, 0xf2, 0xe6, 0xbf, 0x71, 0x43, 0x50, 0xbe, 0x58, 0x05, 0x21, 0x6a,
                    0xfc, 0x5a, 0xff,
                ]
            {
                return Err(Error::Unsupported);
            }
        }
        (3, _) => {
            if u32_value(value)? > 1 {
                return Err(Error::Unsupported);
            }
        }
        (4, _) | (5 | 8 | 9, 3) => {
            if value.len() != 32 {
                return Err(Error::InvalidHeader);
            }
        }
        (6, 3) => validate_aes_rounds(u64_value(value)?)?,
        (7, _) => {
            if value.len() != 16 {
                return Err(Error::InvalidHeader);
            }
        }
        (10, 3) => {
            if ![2, 3].contains(&u32_value(value)?) {
                return Err(Error::Unsupported);
            }
        }
        (11, 4) => dictionary(value, true)?,
        (12, 4) => dictionary(value, false)?,
        (1, _) => {}
        _ => return Err(Error::Unsupported),
    }
    Ok(())
}

fn validate_aes_rounds(rounds: u64) -> Result<(), Error> {
    if rounds == 0 || rounds > 1_000_000 {
        return Err(Error::ResourceLimit);
    }
    Ok(())
}

fn dictionary(bytes: &[u8], kdf: bool) -> Result<(), Error> {
    let mut pos = 0;
    if take(bytes, &mut pos, 2)? != [0, 1] {
        return Err(Error::InvalidHeader);
    }
    let mut entries = HashMap::new();
    loop {
        let kind = take(bytes, &mut pos, 1)?[0];
        if kind == 0 {
            if pos != bytes.len() {
                return Err(Error::InvalidHeader);
            }
            break;
        }
        if entries.len() >= 32 {
            return Err(Error::ResourceLimit);
        }
        let key_len = u32_value(take(bytes, &mut pos, 4)?)? as usize;
        if key_len > 128 {
            return Err(Error::ResourceLimit);
        }
        let key = std::str::from_utf8(take(bytes, &mut pos, key_len)?)
            .map_err(|_| Error::InvalidHeader)?;
        let value_len = u32_value(take(bytes, &mut pos, 4)?)? as usize;
        let value = take(bytes, &mut pos, value_len)?;
        validate_variant(kind, value)?;
        if entries.insert(key, (kind, value)).is_some() {
            return Err(Error::InvalidHeader);
        }
    }
    if kdf {
        validate_kdf(&entries)?;
    }
    Ok(())
}

fn validate_variant(kind: u8, value: &[u8]) -> Result<(), Error> {
    match kind {
        4 | 12 if value.len() == 4 => {}
        5 | 13 if value.len() == 8 => {}
        8 if value.len() == 1 && value[0] <= 1 => {}
        24 => {
            std::str::from_utf8(value).map_err(|_| Error::InvalidHeader)?;
        }
        66 => {}
        _ => return Err(Error::InvalidHeader),
    }
    Ok(())
}

fn validate_kdf(entries: &HashMap<&str, (u8, &[u8])>) -> Result<(), Error> {
    let get = |key: &str, kind: u8| -> Result<&[u8], Error> {
        let (actual, value) = entries.get(key).ok_or(Error::InvalidHeader)?;
        if *actual != kind {
            return Err(Error::InvalidHeader);
        }
        Ok(*value)
    };
    let uuid = get("$UUID", 66)?;
    let salt = get("S", 66)?;
    if salt.len() != 32 {
        return Err(Error::InvalidHeader);
    }
    if uuid
        == [
            0xc9, 0xd9, 0xf3, 0x9a, 0x62, 0x8a, 0x44, 0x60, 0xbf, 0x74, 0x0d, 0x08, 0xc1, 0x8a,
            0x4f, 0xea,
        ]
        || uuid
            == [
                0x7c, 0x02, 0xbb, 0x82, 0x79, 0xa7, 0x4a, 0xc0, 0x92, 0x7d, 0x11, 0x4a, 0x00, 0x64,
                0x82, 0x38,
            ]
    {
        validate_aes_rounds(u64_value(get("R", 5)?)?)?;
    } else if uuid
        == [
            0x9e, 0x29, 0x8b, 0x19, 0x56, 0xdb, 0x47, 0x73, 0xb2, 0x3d, 0xfc, 0x3e, 0xc6, 0xf0,
            0xa1, 0xe6,
        ]
        || uuid
            == [
                0xef, 0x63, 0x6d, 0xdf, 0x8c, 0x29, 0x44, 0x4b, 0x91, 0xf7, 0xa9, 0xa4, 0x03, 0xe3,
                0x0a, 0x0c,
            ]
    {
        let memory = u64_value(get("M", 5)?)?;
        let iterations = u64_value(get("I", 5)?)?;
        let lanes = u32_value(get("P", 4)?)?;
        let version = u32_value(get("V", 4)?)?;
        if !(8 * 1024..=128 * 1024 * 1024).contains(&memory)
            || memory % 1024 != 0
            || !(1..=10).contains(&iterations)
            || !(1..=4).contains(&lanes)
            || ![0x10, 0x13].contains(&version)
        {
            return Err(Error::ResourceLimit);
        }
    } else {
        return Err(Error::Unsupported);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn variants(items: &[(u8, &str, &[u8])]) -> Vec<u8> {
        let mut bytes = vec![0, 1];
        for (kind, key, value) in items {
            bytes.push(*kind);
            bytes.extend_from_slice(&u32::try_from(key.len()).unwrap().to_le_bytes());
            bytes.extend_from_slice(key.as_bytes());
            bytes.extend_from_slice(&u32::try_from(value.len()).unwrap().to_le_bytes());
            bytes.extend_from_slice(value);
        }
        bytes.push(0);
        bytes
    }

    #[test]
    fn header_fields_keep_length_duplicate_and_version_checks() {
        for major in [3, 4] {
            let mut bytes = vec![1];
            bytes.extend_from_slice(&[0; 4][..if major == 3 { 2 } else { 4 }]);
            let mut seen = [false; 13];
            assert_eq!(
                header_field(&bytes, &mut 0, major, &mut seen),
                Ok((1, &[][..]))
            );
            assert_eq!(
                header_field(&bytes, &mut 0, major, &mut seen),
                Err(Error::InvalidHeader)
            );
        }
        let mut seen = [false; 13];
        assert_eq!(
            header_field(&[13], &mut 0, 4, &mut seen),
            Err(Error::InvalidHeader)
        );
        assert_eq!(
            header_field(&[1, 1, 0, 0, 0], &mut 0, 4, &mut seen),
            Err(Error::InvalidHeader)
        );
        assert_eq!(
            header_field(&[1, 0, 0, 1, 0], &mut 0, 4, &mut [false; 13]),
            Err(Error::ResourceLimit)
        );
        for id in [5, 8, 9] {
            assert_eq!(validate_header_field(id, &[0; 32], 3), Ok(()));
            assert_eq!(
                validate_header_field(id, &[0; 31], 3),
                Err(Error::InvalidHeader)
            );
            assert_eq!(
                validate_header_field(id, &[0; 32], 4),
                Err(Error::Unsupported)
            );
        }
    }

    #[test]
    fn variants_keep_exact_widths_boolean_and_utf8_checks() {
        for (kind, len) in [(4, 4), (12, 4), (5, 8), (13, 8)] {
            assert_eq!(validate_variant(kind, &vec![0; len]), Ok(()));
            assert_eq!(
                validate_variant(kind, &vec![0; len - 1]),
                Err(Error::InvalidHeader)
            );
            assert_eq!(
                validate_variant(kind, &vec![0; len + 1]),
                Err(Error::InvalidHeader)
            );
        }
        for value in [&[][..], &[2], &[0, 1]] {
            assert_eq!(validate_variant(8, value), Err(Error::InvalidHeader));
        }
        assert_eq!(validate_variant(8, &[0]), Ok(()));
        assert_eq!(validate_variant(8, &[1]), Ok(()));
        assert_eq!(validate_variant(24, b"synthetic"), Ok(()));
        assert_eq!(validate_variant(24, &[0xff]), Err(Error::InvalidHeader));
        assert_eq!(validate_variant(66, &[0xff]), Ok(()));
        assert_eq!(validate_variant(67, &[]), Err(Error::InvalidHeader));
    }

    #[test]
    fn dictionaries_reject_duplicates_trailing_data_and_resource_excesses() {
        let bytes = variants(&[(66, "synthetic", &[])]);
        assert_eq!(dictionary(&bytes, false), Ok(()));
        assert_eq!(
            dictionary(&bytes[..bytes.len() - 1], false),
            Err(Error::InvalidHeader)
        );
        let mut trailing = bytes;
        trailing.push(0);
        assert_eq!(dictionary(&trailing, false), Err(Error::InvalidHeader));
        assert_eq!(
            dictionary(&variants(&[(66, "same", &[]), (66, "same", &[])]), false),
            Err(Error::InvalidHeader)
        );
        assert_eq!(
            dictionary(&variants(&[(66, &"x".repeat(128), &[])]), false),
            Ok(())
        );
        assert_eq!(
            dictionary(&variants(&[(66, &"x".repeat(129), &[])]), false),
            Err(Error::ResourceLimit)
        );
        let keys: Vec<_> = (0..33).map(|i| i.to_string()).collect();
        let items: Vec<_> = keys.iter().map(|key| (66, key.as_str(), &[][..])).collect();
        assert_eq!(dictionary(&variants(&items[..32]), false), Ok(()));
        assert_eq!(
            dictionary(&variants(&items), false),
            Err(Error::ResourceLimit)
        );
    }

    #[test]
    fn kdf_dictionaries_keep_rounds_argon_bounds_and_required_types() {
        let aes = [
            0xc9, 0xd9, 0xf3, 0x9a, 0x62, 0x8a, 0x44, 0x60, 0xbf, 0x74, 0x0d, 0x08, 0xc1, 0x8a,
            0x4f, 0xea,
        ];
        let argon = [
            0xef, 0x63, 0x6d, 0xdf, 0x8c, 0x29, 0x44, 0x4b, 0x91, 0xf7, 0xa9, 0xa4, 0x03, 0xe3,
            0x0a, 0x0c,
        ];
        let salt = [0; 32];
        for (rounds, expected) in [
            (0u64, Err(Error::ResourceLimit)),
            (1, Ok(())),
            (1_000_000, Ok(())),
            (1_000_001, Err(Error::ResourceLimit)),
        ] {
            assert_eq!(
                dictionary(
                    &variants(&[
                        (66, "$UUID", &aes),
                        (66, "S", &salt),
                        (5, "R", &rounds.to_le_bytes())
                    ]),
                    true
                ),
                expected
            );
            assert_eq!(validate_header_field(6, &rounds.to_le_bytes(), 3), expected);
        }
        for (memory, iterations, lanes, version, expected) in [
            (8 * 1024u64, 1u64, 1u32, 0x10u32, Ok(())),
            (128 * 1024 * 1024, 10, 4, 0x13, Ok(())),
            (8 * 1024 - 1, 1, 1, 0x13, Err(Error::ResourceLimit)),
            (
                128 * 1024 * 1024 + 1024,
                1,
                1,
                0x13,
                Err(Error::ResourceLimit),
            ),
            (8 * 1024 + 1, 1, 1, 0x13, Err(Error::ResourceLimit)),
            (8 * 1024, 0, 1, 0x13, Err(Error::ResourceLimit)),
            (8 * 1024, 11, 1, 0x13, Err(Error::ResourceLimit)),
            (8 * 1024, 1, 0, 0x13, Err(Error::ResourceLimit)),
            (8 * 1024, 1, 5, 0x13, Err(Error::ResourceLimit)),
            (8 * 1024, 1, 1, 0x12, Err(Error::ResourceLimit)),
        ] {
            let bytes = variants(&[
                (66, "$UUID", &argon),
                (66, "S", &salt),
                (5, "M", &memory.to_le_bytes()),
                (5, "I", &iterations.to_le_bytes()),
                (4, "P", &lanes.to_le_bytes()),
                (4, "V", &version.to_le_bytes()),
            ]);
            assert_eq!(dictionary(&bytes, true), expected);
        }
        assert_eq!(
            dictionary(&variants(&[(66, "$UUID", &argon), (66, "S", &salt)]), true),
            Err(Error::InvalidHeader)
        );
        assert_eq!(
            dictionary(
                &variants(&[
                    (66, "$UUID", &aes),
                    (66, "S", &salt[..31]),
                    (5, "R", &1u64.to_le_bytes())
                ]),
                true
            ),
            Err(Error::InvalidHeader)
        );
        assert_eq!(
            dictionary(
                &variants(&[
                    (66, "$UUID", &aes),
                    (66, "S", &salt),
                    (13, "R", &1u64.to_le_bytes())
                ]),
                true
            ),
            Err(Error::InvalidHeader)
        );
        assert_eq!(
            dictionary(
                &variants(&[(66, "$UUID", &[0; 16]), (66, "S", &salt)]),
                true
            ),
            Err(Error::Unsupported)
        );
    }
}
