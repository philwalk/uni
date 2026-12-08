//! NumPy's `.npy` and `.npz` files: `np.save`, `np.savez` and `np.load`.
//!
//! A `.npz` is read and written uncompressed, as `np.savez` writes it; a member that
//! `np.savez_compressed` deflated is refused with an error naming it. Arrays of any NumPy
//! number type are read as `f64`; arrays are written as `float64`. One or two dimensions.

use std::collections::BTreeMap;
use std::fs;
use std::io;
use std::path::Path;

use crate::udata::MatD;

/// An array as a `.npy` file holds it: its shape and its elements in row order.
#[derive(Clone, Debug, PartialEq)]
pub struct NpArray {
    /// The length of each dimension.
    pub shape: Vec<usize>,
    /// The elements, row by row.
    pub data: Vec<f64>,
}

impl NpArray {
    /// The elements, row by row.
    #[must_use]
    pub fn to_vec(&self) -> Vec<f64> {
        self.data.clone()
    }

    /// The array as a matrix: one row for a one-dimensional array.
    ///
    /// # Panics
    /// If the array has more than two dimensions.
    #[must_use]
    pub fn to_mat(&self) -> MatD {
        assert!(self.shape.len() <= 2, "a matrix has at most two dimensions");
        let (rows, cols) = match self.shape[..] {
            [rows, cols] => (rows, cols),
            _ => (1, self.data.len()),
        };
        MatD::create(self.data.clone(), rows, cols)
    }
}

impl From<&[f64]> for NpArray {
    fn from(x: &[f64]) -> Self {
        Self {
            shape: vec![x.len()],
            data: x.to_vec(),
        }
    }
}

impl From<&Vec<f64>> for NpArray {
    fn from(x: &Vec<f64>) -> Self {
        x.as_slice().into()
    }
}

impl From<&MatD> for NpArray {
    fn from(m: &MatD) -> Self {
        Self {
            shape: vec![m.rows(), m.cols()],
            data: m.toArray(),
        }
    }
}

fn bad(message: String) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}

/// The bytes of a `.npy` file holding `array` as `float64`.
fn npy_bytes(array: &NpArray) -> Vec<u8> {
    let shape = match array.shape[..] {
        [n] => format!("({n},)"),
        _ => format!(
            "({})",
            array
                .shape
                .iter()
                .map(usize::to_string)
                .collect::<Vec<_>>()
                .join(", ")
        ),
    };
    let mut header = format!("{{'descr': '<f8', 'fortran_order': False, 'shape': {shape}, }}");
    // the header ends in a newline and the data starts at a multiple of 64
    let padding = 64 - (10 + header.len() + 1) % 64;
    header.push_str(&" ".repeat(padding));
    header.push('\n');
    let mut out = Vec::with_capacity(10 + header.len() + 8 * array.data.len());
    out.extend_from_slice(b"\x93NUMPY\x01\x00");
    out.extend_from_slice(&(header.len() as u16).to_le_bytes());
    out.extend_from_slice(header.as_bytes());
    for v in &array.data {
        out.extend_from_slice(&v.to_le_bytes());
    }
    out
}

/// The text between `key` and the next `,` or `)` that closes its value.
fn header_value<'a>(header: &'a str, key: &str) -> Option<&'a str> {
    let rest = &header[header.find(key)? + key.len()..];
    let rest = rest.trim_start_matches([':', ' ']);
    let end = if rest.starts_with('(') {
        rest.find(')')? + 1
    } else {
        rest.find(',')?
    };
    Some(rest[..end].trim())
}

fn le<const N: usize>(bytes: &[u8]) -> [u8; N] {
    let mut out = [0_u8; N];
    out.copy_from_slice(&bytes[..N]);
    out
}

/// The elements of `data` under NumPy type `descr`, as `f64`.
#[expect(
    clippy::cast_precision_loss,
    reason = "a 64-bit integer read as the nearest double, as NumPy's astype(float64)"
)]
fn elements(descr: &str, data: &[u8]) -> io::Result<Vec<f64>> {
    let kind = descr.trim_start_matches(['<', '|', '=']);
    if descr.starts_with('>') {
        return Err(bad(format!("big-endian arrays ({descr}) are not read")));
    }
    let read: (usize, fn(&[u8]) -> f64) = match kind {
        "f8" => (8, |b| f64::from_le_bytes(le(b))),
        "f4" => (4, |b| f64::from(f32::from_le_bytes(le(b)))),
        "i8" => (8, |b| i64::from_le_bytes(le(b)) as f64),
        "u8" => (8, |b| u64::from_le_bytes(le(b)) as f64),
        "i4" => (4, |b| f64::from(i32::from_le_bytes(le(b)))),
        "u4" => (4, |b| f64::from(u32::from_le_bytes(le(b)))),
        "i2" => (2, |b| f64::from(i16::from_le_bytes(le(b)))),
        "u2" => (2, |b| f64::from(u16::from_le_bytes(le(b)))),
        "i1" => (1, |b| f64::from(i8::from_le_bytes(le(b)))),
        "u1" | "b1" => (1, |b| f64::from(b[0])),
        other => return Err(bad(format!("arrays of NumPy type {other} are not read"))),
    };
    let (width, value) = read;
    if !data.len().is_multiple_of(width) {
        return Err(bad(format!(
            "{} bytes do not hold whole {descr} elements",
            data.len()
        )));
    }
    Ok(data.chunks_exact(width).map(value).collect())
}

/// The array a `.npy` file's bytes hold.
fn parse_npy(bytes: &[u8]) -> io::Result<NpArray> {
    if bytes.len() < 10 || &bytes[..6] != b"\x93NUMPY" {
        return Err(bad("not a .npy file".to_owned()));
    }
    let (start, length) = if bytes[6] == 1 {
        (10, usize::from(u16::from_le_bytes(le(&bytes[8..]))))
    } else {
        if bytes.len() < 12 {
            return Err(bad("a truncated .npy header".to_owned()));
        }
        (12, u32::from_le_bytes(le(&bytes[8..])) as usize)
    };
    let header = bytes
        .get(start..start + length)
        .and_then(|h| std::str::from_utf8(h).ok())
        .ok_or_else(|| bad("a truncated .npy header".to_owned()))?;
    let field = |key: &str| {
        header_value(header, key).ok_or_else(|| bad(format!("no {key} in the .npy header")))
    };
    if field("'fortran_order'")? != "False" {
        return Err(bad(
            "column-ordered (Fortran) arrays are not read".to_owned()
        ));
    }
    let shape: Vec<usize> = field("'shape'")?
        .trim_matches(['(', ')'])
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.parse().map_err(|e| bad(format!("a shape of {s}: {e}"))))
        .collect::<io::Result<_>>()?;
    let data = elements(
        field("'descr'")?.trim_matches('\''),
        &bytes[start + length..],
    )?;
    if data.len() != shape.iter().product::<usize>() {
        return Err(bad(format!(
            "{} elements for a shape of {shape:?}",
            data.len()
        )));
    }
    Ok(NpArray { shape, data })
}

/// The CRC-32 a zip archive records for `bytes`.
fn crc32(bytes: &[u8]) -> u32 {
    let mut crc = 0xFFFF_FFFF_u32;
    for &byte in bytes {
        crc ^= u32::from(byte);
        for _ in 0..8 {
            crc = (crc >> 1) ^ (0xEDB8_8320 & 0_u32.wrapping_sub(crc & 1));
        }
    }
    !crc
}

/// An uncompressed zip archive of the named members.
fn zip_bytes(members: &[(String, Vec<u8>)]) -> io::Result<Vec<u8>> {
    let narrow = |n: usize| {
        u32::try_from(n).map_err(|e| bad(format!("a .npz past 4 GiB is not written: {e}")))
    };
    let (mut out, mut directory) = (Vec::new(), Vec::new());
    for (name, data) in members {
        let offset = narrow(out.len())?;
        // version 2.0, no flags, stored, 1980-01-01 00:00
        let mut entry = vec![20, 0, 0, 0, 0, 0, 0, 0, 0x21, 0];
        entry.extend_from_slice(&crc32(data).to_le_bytes());
        entry.extend_from_slice(&narrow(data.len())?.to_le_bytes());
        entry.extend_from_slice(&narrow(data.len())?.to_le_bytes());
        entry.extend_from_slice(&(name.len() as u16).to_le_bytes());
        entry.extend_from_slice(&[0, 0]);
        out.extend_from_slice(b"PK\x03\x04");
        out.extend_from_slice(&entry);
        out.extend_from_slice(name.as_bytes());
        out.extend_from_slice(data);
        directory.extend_from_slice(b"PK\x01\x02\x14\x00");
        directory.extend_from_slice(&entry);
        // no comment, disk 0, no attributes
        directory.extend_from_slice(&[0; 10]);
        directory.extend_from_slice(&offset.to_le_bytes());
        directory.extend_from_slice(name.as_bytes());
    }
    let (at, size, count) = (
        narrow(out.len())?,
        narrow(directory.len())?,
        members.len() as u16,
    );
    out.extend_from_slice(&directory);
    out.extend_from_slice(b"PK\x05\x06\x00\x00\x00\x00");
    out.extend_from_slice(&count.to_le_bytes());
    out.extend_from_slice(&count.to_le_bytes());
    out.extend_from_slice(&size.to_le_bytes());
    out.extend_from_slice(&at.to_le_bytes());
    out.extend_from_slice(&[0, 0]);
    Ok(out)
}

/// The members of a zip archive, by its central directory.
fn zip_members(bytes: &[u8]) -> io::Result<Vec<(String, &[u8])>> {
    let truncated = || bad("a truncated .npz".to_owned());
    let end = (0..bytes.len().saturating_sub(21))
        .rev()
        .find(|&i| &bytes[i..i + 4] == b"PK\x05\x06")
        .ok_or_else(|| bad("not a .npz file".to_owned()))?;
    let count = usize::from(u16::from_le_bytes(le(&bytes[end + 10..])));
    let mut at = u32::from_le_bytes(le(&bytes[end + 16..])) as usize;
    let mut members = Vec::with_capacity(count);
    for _ in 0..count {
        let entry = bytes.get(at..at + 46).ok_or_else(truncated)?;
        if &entry[..4] != b"PK\x01\x02" {
            return Err(bad("a damaged .npz directory".to_owned()));
        }
        let word = |i: usize| u32::from_le_bytes(le(&entry[i..])) as usize;
        let short = |i: usize| usize::from(u16::from_le_bytes(le(&entry[i..])));
        let (method, size, local) = (short(10), word(20), word(42));
        let name_bytes = bytes
            .get(at + 46..at + 46 + short(28))
            .ok_or_else(truncated)?;
        let name = String::from_utf8_lossy(name_bytes).into_owned();
        if method != 0 {
            return Err(bad(format!(
                "{name} is compressed: write the file with np.savez, not np.savez_compressed"
            )));
        }
        if size == 0xFFFF_FFFF || local == 0xFFFF_FFFF {
            return Err(bad(format!("{name} is past 4 GiB, which is not read")));
        }
        let header = bytes.get(local..local + 30).ok_or_else(truncated)?;
        let skip = |i: usize| usize::from(u16::from_le_bytes(le(&header[i..])));
        let start = local + 30 + skip(26) + skip(28);
        members.push((name, bytes.get(start..start + size).ok_or_else(truncated)?));
        at += 46 + short(28) + short(30) + short(32);
    }
    Ok(members)
}

/// `np.save(path, x)`: one array as a `.npy` file of `float64`.
///
/// # Errors
/// If the file cannot be written.
pub fn save(path: impl AsRef<Path>, array: impl Into<NpArray>) -> io::Result<()> {
    fs::write(path, npy_bytes(&array.into()))
}

/// `np.savez(path, name=array, ...)`: the named arrays as an uncompressed `.npz` of `float64`.
///
/// # Errors
/// If the file cannot be written or would pass 4 GiB.
pub fn savez(path: impl AsRef<Path>, arrays: &[(&str, NpArray)]) -> io::Result<()> {
    let members: Vec<(String, Vec<u8>)> = arrays
        .iter()
        .map(|(name, array)| (format!("{name}.npy"), npy_bytes(array)))
        .collect();
    fs::write(path, zip_bytes(&members)?)
}

/// `np.load(path)`: the arrays of a `.npz` by name, or the one array of a `.npy` as `arr_0`.
///
/// # Errors
/// If the file cannot be read, is neither format, holds a compressed member, or holds an array
/// of a type or layout that is not read.
pub fn load(path: impl AsRef<Path>) -> io::Result<BTreeMap<String, NpArray>> {
    let bytes = fs::read(path)?;
    if bytes.starts_with(b"\x93NUMPY") {
        return Ok(BTreeMap::from([("arr_0".to_owned(), parse_npy(&bytes)?)]));
    }
    zip_members(&bytes)?
        .into_iter()
        .map(|(name, data)| {
            let name = name.strip_suffix(".npy").unwrap_or(&name).to_owned();
            Ok((name, parse_npy(data)?))
        })
        .collect()
}
