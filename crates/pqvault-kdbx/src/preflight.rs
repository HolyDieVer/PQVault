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
        if pos > MAX_HEADER {
            return Err(Error::ResourceLimit);
        }
        let id = take(bytes, &mut pos, 1)?[0] as usize;
        if id > 12 || seen[id] {
            return Err(Error::InvalidHeader);
        }
        seen[id] = true;
        let len = if major == 3 {
            u16::from_le_bytes(
                take(bytes, &mut pos, 2)?
                    .try_into()
                    .map_err(|_| Error::InvalidHeader)?,
            ) as usize
        } else {
            u32_value(take(bytes, &mut pos, 4)?)? as usize
        };
        if len > MAX_HEADER || pos.checked_add(len).is_none_or(|p| p > MAX_HEADER) {
            return Err(Error::ResourceLimit);
        }
        let value = take(bytes, &mut pos, len)?;
        if id == 0 {
            if value != [13, 10, 13, 10] && !(major == 4 && value.is_empty()) {
                return Err(Error::InvalidHeader);
            }
            break;
        }
        match id {
            2 => {
                if value.len() != 16 {
                    return Err(Error::InvalidHeader);
                }
                // AES256 only in the tested exchange profile; no untested fallback.
                if value
                    != [
                        0x31, 0xc1, 0xf2, 0xe6, 0xbf, 0x71, 0x43, 0x50, 0xbe, 0x58, 0x05, 0x21,
                        0x6a, 0xfc, 0x5a, 0xff,
                    ]
                {
                    return Err(Error::Unsupported);
                }
            }
            3 => {
                if u32_value(value)? > 1 {
                    return Err(Error::Unsupported);
                }
            }
            4 => {
                if value.len() != 32 {
                    return Err(Error::InvalidHeader);
                }
            }
            5 if major == 3 => {
                if value.len() != 32 {
                    return Err(Error::InvalidHeader);
                }
            }
            6 if major == 3 => {
                let rounds = u64_value(value)?;
                if rounds == 0 || rounds > 1_000_000 {
                    return Err(Error::ResourceLimit);
                }
            }
            7 => {
                if value.len() != 16 {
                    return Err(Error::InvalidHeader);
                }
            }
            8 | 9 if major == 3 => {
                if value.len() != 32 {
                    return Err(Error::InvalidHeader);
                }
            }
            10 if major == 3 => {
                if ![2, 3].contains(&u32_value(value)?) {
                    return Err(Error::Unsupported);
                }
            }
            11 if major == 4 => {
                dictionary(value, true)?;
            }
            12 if major == 4 => {
                dictionary(value, false)?;
            }
            1 => {}
            _ => return Err(Error::Unsupported),
        }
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
        match kind {
            4 | 12 if value_len == 4 => {}
            5 | 13 if value_len == 8 => {}
            8 if value_len == 1 && value[0] <= 1 => {}
            24 => {
                std::str::from_utf8(value).map_err(|_| Error::InvalidHeader)?;
            }
            66 => {}
            _ => return Err(Error::InvalidHeader),
        }
        if entries.insert(key, (kind, value)).is_some() {
            return Err(Error::InvalidHeader);
        }
    }
    if !kdf {
        return Ok(());
    }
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
        let rounds = u64_value(get("R", 5)?)?;
        if rounds == 0 || rounds > 1_000_000 {
            return Err(Error::ResourceLimit);
        }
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
