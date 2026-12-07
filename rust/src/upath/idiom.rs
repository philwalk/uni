//! `std::path` / `std::fs` and Python `pathlib` / `os.path` spellings on [`UPath`].
//!
//! The camelCase methods mirror the Scala API. These are the names a Rust or Python
//! developer reaches for first, so a script can be written by guessing:
//!
//! - **Construction** is total and uses the process-wide context: [`UPath::new`],
//!   `UPath::from("…")`, `"…".parse::<UPath>()`, [`UPath::cwd`], [`UPath::home`].
//! - **`std` interop**: `UPath` is `AsRef<Path>` and derefs to [`Path`] in native form, so it
//!   goes straight into `fs::read_dir(&p)`, `File::open(&p)` or `Command::arg(&p)`, and every
//!   `Path` method without a counterpart here (`metadata`, `read_dir`, `components`,
//!   `to_string_lossy`, `starts_with`, …) is callable on it.
//! - **`Display`** and [`UPath::display`] print the forward-slash form on every platform.
//! - **Joining**: [`UPath::join`], `joinpath`, and the `/` operator.
//!
//! Where a name exists in both `std` and `pathlib` the two spellings are one method's aliases.
//! snake_case here follows the crate's contract: no Scala method carries the name.
//!
//! Two `std` names keep their Scala-mirroring signatures and are the exceptions to guess-ability:
//! [`UPath::extension`] returns `Result<Option<&str>, _>` and [`UPath::parent`] returns a `UPath`
//! (a root is its own parent). `pathlib`'s `resolve()` is [`UPath::canonicalize`]; the name
//! `resolve` is the context-taking constructor.

use std::cmp::Ordering;
use std::convert::Infallible;
use std::ffi::OsStr;
use std::fmt;
use std::fs;
use std::hash::Hash;
use std::hash::Hasher;
use std::io;
use std::ops::Deref;
use std::ops::Div;
use std::path::Path;
use std::path::PathBuf;
use std::str::FromStr;
use std::time::SystemTime;

use crate::upath::PathContext;
use crate::upath::UPath;
use crate::upath::io::Charset;
use crate::upath::walk::DirIter;

impl fmt::Display for UPath {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.pad(self.posx())
    }
}

impl AsRef<Path> for UPath {
    fn as_ref(&self) -> &Path {
        self.native()
    }
}

impl AsRef<OsStr> for UPath {
    fn as_ref(&self) -> &OsStr {
        self.native().as_os_str()
    }
}

impl Deref for UPath {
    type Target = Path;

    fn deref(&self) -> &Path {
        self.native()
    }
}

/// Equality, ordering and hashing are on the forward-slash form, exactly as `PathBuf` compares:
/// case matters on every platform. [`UPath::isSameFile`] is the test that folds case.
impl PartialEq for UPath {
    fn eq(&self, other: &Self) -> bool {
        self.posx() == other.posx()
    }
}

impl Eq for UPath {}

impl Hash for UPath {
    fn hash<H: Hasher>(&self, state: &mut H) {
        self.posx().hash(state);
    }
}

impl PartialOrd for UPath {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for UPath {
    fn cmp(&self, other: &Self) -> Ordering {
        self.posx().cmp(other.posx())
    }
}

impl From<&str> for UPath {
    fn from(s: &str) -> Self {
        Self::new(s)
    }
}

impl From<&String> for UPath {
    fn from(s: &String) -> Self {
        Self::new(s)
    }
}

impl From<String> for UPath {
    fn from(s: String) -> Self {
        Self::new(s)
    }
}

impl From<&Path> for UPath {
    fn from(p: &Path) -> Self {
        Self::new(p.to_string_lossy())
    }
}

impl From<&PathBuf> for UPath {
    fn from(p: &PathBuf) -> Self {
        Self::new(p.to_string_lossy())
    }
}

impl From<PathBuf> for UPath {
    fn from(p: PathBuf) -> Self {
        Self::new(p.to_string_lossy())
    }
}

impl From<UPath> for PathBuf {
    fn from(p: UPath) -> Self {
        p.as_std_path()
    }
}

impl FromStr for UPath {
    type Err = Infallible;

    fn from_str(s: &str) -> Result<Self, Infallible> {
        Ok(Self::new(s))
    }
}

/// `dir / "name"`, as `pathlib` and os-lib spell [`UPath::join`].
impl<S: AsRef<str>> Div<S> for &UPath {
    type Output = UPath;

    fn div(self, rhs: S) -> UPath {
        self.join(rhs)
    }
}

impl<S: AsRef<str>> Div<S> for UPath {
    type Output = Self;

    fn div(self, rhs: S) -> Self {
        self.join(rhs)
    }
}

fn bad_path_refused() -> io::Error {
    io::Error::new(
        io::ErrorKind::InvalidInput,
        "not a representable path on this filesystem",
    )
}

impl UPath {
    /// Resolves `input` against the process-wide context
    /// ([`PathContext::default_context`]). Total: a string the filesystem cannot represent
    /// comes back as a BadPath member ([`Self::isBadPath`]), which names no file.
    ///
    /// [`Self::resolve`] is the form that takes an explicit context and reports the error.
    #[must_use]
    pub fn new(input: impl AsRef<str>) -> Self {
        Self::resolve_total(PathContext::default_context(), input.as_ref())
    }

    /// The working directory. `Path.cwd()`, `env::current_dir`.
    #[must_use]
    pub fn cwd() -> Self {
        Self::new(".")
    }

    /// The user's home directory. `Path.home()`.
    #[must_use]
    pub fn home() -> Self {
        Self::new("~")
    }

    /// The forward-slash form, the same text `Display` prints. Shadows `Path::display`, whose
    /// native rendering is [`Self::localpath`].
    #[must_use]
    pub fn display(&self) -> &str {
        self.posx()
    }

    /// Alias for [`Self::posx`].
    #[must_use]
    pub fn as_str(&self) -> &str {
        self.posx()
    }

    /// Alias for [`Self::posx`]. `PurePath.as_posix()`.
    #[must_use]
    pub fn as_posix(&self) -> &str {
        self.posx()
    }

    /// The final name element, `None` for a root. `Path::file_name`.
    #[must_use]
    pub fn file_name(&self) -> Option<&str> {
        self.last().ok()
    }

    /// The final name element, empty for a root. `PurePath.name`.
    #[must_use]
    pub fn name(&self) -> &str {
        self.file_name().unwrap_or("")
    }

    /// Alias for [`Self::name`]. `os.path.basename`.
    #[must_use]
    pub fn basename(&self) -> &str {
        self.name()
    }

    /// The final name element without its last extension, `None` for a root.
    /// `Path::file_stem`: a dotfile keeps its whole name, where [`Self::baseName`] gives `""`.
    #[must_use]
    pub fn file_stem(&self) -> Option<&str> {
        self.file_name().map(|n| match n.rfind('.') {
            Some(i) if i > 0 => &n[..i],
            _ => n,
        })
    }

    /// As [`Self::file_stem`], empty for a root. `PurePath.stem`.
    #[must_use]
    pub fn stem(&self) -> &str {
        self.file_stem().unwrap_or("")
    }

    /// The last extension with its dot, or empty. `PurePath.suffix`; alias for
    /// [`Self::dotsuffix`] made total.
    #[must_use]
    pub fn suffix(&self) -> &str {
        self.dotsuffix().unwrap_or("")
    }

    /// The parent directory; a root is its own. `os.path.dirname`; alias for
    /// [`Self::getParentNonNull`].
    #[must_use]
    pub fn dirname(&self) -> Self {
        self.getParentNonNull()
    }

    /// This path with `child` appended. `Path::join`: an absolute `child` (rooted, drive
    /// qualified or `~`) replaces this path, resolved through the mount table.
    #[must_use]
    pub fn join(&self, child: impl AsRef<str>) -> Self {
        let child = child.as_ref().replace('\\', "/");
        let b = child.as_bytes();
        let absolute = child.starts_with('/')
            || child.starts_with('~')
            || (self.ctx().is_windows && b.len() >= 2 && b[1] == b':');
        if absolute {
            Self::resolve_total(self.ctx(), &child)
        } else if child.is_empty() {
            self.clone()
        } else {
            let base = self.posx().trim_end_matches('/');
            Self::resolve_total(self.ctx(), &format!("{base}/{child}"))
        }
    }

    /// Alias for [`Self::join`]. `PurePath.joinpath`.
    #[must_use]
    pub fn joinpath(&self, child: impl AsRef<str>) -> Self {
        self.join(child)
    }

    /// The sibling called `name`. `Path::with_file_name`.
    #[must_use]
    pub fn with_file_name(&self, name: impl AsRef<str>) -> Self {
        self.getParentNonNull().join(name)
    }

    /// Alias for [`Self::with_file_name`]. `PurePath.with_name`.
    #[must_use]
    pub fn with_name(&self, name: impl AsRef<str>) -> Self {
        self.with_file_name(name)
    }

    /// This path with its extension replaced, or removed when `ext` is empty. `ext` may be
    /// given with or without its dot. `Path::with_extension`.
    #[must_use]
    pub fn with_extension(&self, ext: impl AsRef<str>) -> Self {
        let ext = ext.as_ref().trim_start_matches('.');
        if ext.is_empty() {
            self.with_file_name(self.stem())
        } else {
            self.with_file_name(format!("{}.{ext}", self.stem()))
        }
    }

    /// Alias for [`Self::with_extension`]. `PurePath.with_suffix`.
    #[must_use]
    pub fn with_suffix(&self, suffix: impl AsRef<str>) -> Self {
        self.with_extension(suffix)
    }

    /// This path with its stem replaced and its extension kept. `PurePath.with_stem`.
    #[must_use]
    pub fn with_stem(&self, stem: impl AsRef<str>) -> Self {
        self.with_file_name(format!("{}{}", stem.as_ref(), self.suffix()))
    }

    /// Alias for [`Self::isFile`].
    #[must_use]
    pub fn is_file(&self) -> bool {
        self.isFile()
    }

    /// Alias for [`Self::isDirectory`].
    #[must_use]
    pub fn is_dir(&self) -> bool {
        self.isDirectory()
    }

    /// Alias for [`Self::isSymbolicLink`].
    #[must_use]
    pub fn is_symlink(&self) -> bool {
        self.isSymbolicLink()
    }

    /// Alias for [`Self::isSameFile`]. `Path.samefile`.
    #[must_use]
    pub fn samefile(&self, other: &Self) -> bool {
        self.isSameFile(other)
    }

    /// The size in bytes, `0` when the path does not exist. `os.path.getsize`, `Files.size`;
    /// [`Self::length`] as a `u64`.
    #[must_use]
    pub fn size(&self) -> u64 {
        fs::metadata(self.native()).map_or(0, |m| m.len())
    }

    /// The absolute, normalised path, without consulting the filesystem. `Path.absolute()`,
    /// `std::path::absolute`; alias for [`Self::abspath`].
    #[must_use]
    pub fn absolute(&self) -> Self {
        self.abspath()
    }

    /// The path with symlinks resolved, never in `\\?\` form. `fs::canonicalize`,
    /// `Path.resolve(strict=True)`. [`Self::realPath`] is the form that tolerates a missing tail.
    ///
    /// # Errors
    /// `NotFound` when the path does not exist.
    pub fn canonicalize(&self) -> io::Result<Self> {
        if self.exists() {
            Ok(self.realPath())
        } else {
            Err(io::Error::new(
                io::ErrorKind::NotFound,
                format!("no such file or directory: {self}"),
            ))
        }
    }

    /// This path relative to `base`, `None` unless it lies at or below `base`.
    /// `PurePath.relative_to`, `Path::strip_prefix`.
    #[must_use]
    pub fn relative_to(&self, base: &Self) -> Option<Self> {
        self.below(base)
    }

    /// The whole file as UTF-8 text. `fs::read_to_string`.
    ///
    /// # Errors
    /// Any read failure, or invalid UTF-8. [`Self::contentAsString`] falls back to Latin-1.
    pub fn read_to_string(&self) -> io::Result<String> {
        self.try_content_string(Charset::Utf8)
    }

    /// Alias for [`Self::read_to_string`]. `Path.read_text`.
    ///
    /// # Errors
    /// As [`Self::read_to_string`].
    pub fn read_text(&self) -> io::Result<String> {
        self.read_to_string()
    }

    /// The whole file as bytes. `fs::read`; alias for [`Self::try_bytes`].
    ///
    /// # Errors
    /// Any read failure.
    pub fn read(&self) -> io::Result<Vec<u8>> {
        self.try_bytes()
    }

    /// Alias for [`Self::read`]. `Path.read_bytes`.
    ///
    /// # Errors
    /// Any read failure.
    pub fn read_bytes(&self) -> io::Result<Vec<u8>> {
        self.try_bytes()
    }

    /// Writes `text`, replacing any content. `Path.write_text`; alias for [`Self::try_write`].
    ///
    /// # Errors
    /// Any write failure.
    pub fn write_text(&self, text: impl AsRef<str>) -> io::Result<()> {
        self.try_write(text.as_ref())
    }

    /// Writes `bytes`, replacing any content. `Path.write_bytes`, `fs::write`.
    ///
    /// # Errors
    /// Any write failure.
    pub fn write_bytes(&self, bytes: impl AsRef<[u8]>) -> io::Result<()> {
        self.writable()?;
        fs::write(self.native(), bytes)
    }

    /// Creates this directory; its parent must exist. `fs::create_dir`.
    ///
    /// # Errors
    /// The directory exists, the parent does not, or the creation fails.
    pub fn create_dir(&self) -> io::Result<()> {
        self.writable()?;
        fs::create_dir(self.native())
    }

    /// Alias for [`Self::create_dir`]. `Path.mkdir()`.
    ///
    /// # Errors
    /// As [`Self::create_dir`].
    pub fn mkdir(&self) -> io::Result<()> {
        self.create_dir()
    }

    /// Creates this directory and any missing parents. `fs::create_dir_all`,
    /// `Path.mkdir(parents=True, exist_ok=True)`, `os.makedirs`. [`Self::mkdirs`] reports a `bool`.
    ///
    /// # Errors
    /// Any creation failure, including a file occupying the name.
    pub fn create_dir_all(&self) -> io::Result<()> {
        self.writable()?;
        fs::create_dir_all(self.native())
    }

    /// Alias for [`Self::create_dir_all`]. `os.makedirs`.
    ///
    /// # Errors
    /// As [`Self::create_dir_all`].
    pub fn makedirs(&self) -> io::Result<()> {
        self.create_dir_all()
    }

    /// Removes this file. `fs::remove_file`.
    ///
    /// # Errors
    /// The file is absent or a directory, or the removal fails.
    pub fn remove_file(&self) -> io::Result<()> {
        fs::remove_file(self.native())
    }

    /// Alias for [`Self::remove_file`]. `Path.unlink`.
    ///
    /// # Errors
    /// As [`Self::remove_file`].
    pub fn unlink(&self) -> io::Result<()> {
        self.remove_file()
    }

    /// Removes this empty directory. `fs::remove_dir`.
    ///
    /// # Errors
    /// The directory is absent or not empty, or the removal fails.
    pub fn remove_dir(&self) -> io::Result<()> {
        fs::remove_dir(self.native())
    }

    /// Alias for [`Self::remove_dir`]. `Path.rmdir`.
    ///
    /// # Errors
    /// As [`Self::remove_dir`].
    pub fn rmdir(&self) -> io::Result<()> {
        self.remove_dir()
    }

    /// Removes this directory and everything below it. `fs::remove_dir_all`, `shutil.rmtree`.
    ///
    /// # Errors
    /// The directory is absent, or any removal fails.
    pub fn remove_dir_all(&self) -> io::Result<()> {
        fs::remove_dir_all(self.native())
    }

    /// Alias for [`Self::remove_dir_all`]. `shutil.rmtree`.
    ///
    /// # Errors
    /// As [`Self::remove_dir_all`].
    pub fn rmtree(&self) -> io::Result<()> {
        self.remove_dir_all()
    }

    /// Creates the file when absent and sets its modification time to now. `Path.touch`.
    ///
    /// # Errors
    /// The file cannot be created or its time cannot be set.
    pub fn touch(&self) -> io::Result<()> {
        self.writable()?;
        let file = fs::File::options()
            .append(true)
            .create(true)
            .open(self.native())?;
        file.set_modified(SystemTime::now())
    }

    /// Renames this path to `to`, replacing a file already there. `fs::rename`, `Path.replace`.
    /// [`Self::renameTo`] takes an overwrite flag.
    ///
    /// # Errors
    /// Any rename failure.
    pub fn rename(&self, to: &Self) -> io::Result<()> {
        to.writable()?;
        fs::rename(self.native(), to.native())
    }

    /// Copies this file's content and permissions to `to`, replacing a file already there, and
    /// returns the byte count. `fs::copy`, `shutil.copy`. [`Self::copyTo`] takes an overwrite flag.
    ///
    /// # Errors
    /// Any copy failure.
    pub fn copy(&self, to: &Self) -> io::Result<u64> {
        to.writable()?;
        fs::copy(self.native(), to.native())
    }

    /// The directory's entries, lazily, in filesystem order. `Path.iterdir`; alias for
    /// [`Self::pathsIter`]. [`Self::paths`] is the sorted listing.
    #[must_use]
    pub fn iterdir(&self) -> DirIter {
        self.pathsIter()
    }

    /// The names of the directory's entries, sorted. `os.listdir`.
    #[must_use]
    pub fn listdir(&self) -> Vec<String> {
        self.paths().iter().map(|p| p.name().to_owned()).collect()
    }

    /// The paths below this directory that match `pattern`, sorted. `Path.glob`.
    ///
    /// `pattern` is `/`-separated and relative. Within a segment `*` matches any run of
    /// characters, `?` one character and `[a-z]` / `[!a-z]` a class; a `**` segment matches any
    /// depth of directories, this one included. Case is folded where the context folds it
    /// (Windows, macOS). Symlinked directories are listed but `**` does not descend into them.
    #[must_use]
    pub fn glob(&self, pattern: &str) -> Vec<Self> {
        let fold = self.ctx().case_fold;
        let pattern = if fold {
            pattern.to_lowercase()
        } else {
            pattern.to_owned()
        };
        let segs: Vec<Vec<char>> = pattern
            .split(['/', '\\'])
            .filter(|s| !s.is_empty())
            .map(|s| s.chars().collect())
            .collect();
        let mut out = Vec::new();
        if !segs.is_empty() {
            glob_walk(self, &segs, fold, &mut out);
        }
        out.sort_by_cached_key(|p| (p.posx().to_lowercase(), p.posx().to_owned()));
        out
    }

    /// As [`Self::glob`] at any depth: `rglob("*.rs")` is `glob("**/*.rs")`. `Path.rglob`.
    #[must_use]
    pub fn rglob(&self, pattern: &str) -> Vec<Self> {
        self.glob(&format!("**/{pattern}"))
    }

    /// Refuses a BadPath member, which must never come into existence.
    fn writable(&self) -> io::Result<()> {
        if self.isBadPath() {
            Err(bad_path_refused())
        } else {
            Ok(())
        }
    }
}

fn glob_walk(dir: &UPath, segs: &[Vec<char>], fold: bool, out: &mut Vec<UPath>) {
    let Some((seg, rest)) = segs.split_first() else {
        out.push(dir.clone());
        return;
    };
    if seg.as_slice() == ['*', '*'] {
        glob_walk(dir, rest, fold, out);
        for sub in dir.subdirs() {
            if !sub.isSymbolicLink() {
                glob_walk(&sub, segs, fold, out);
            }
        }
        return;
    }
    for entry in dir.paths() {
        let name: Vec<char> = if fold {
            entry.name().to_lowercase().chars().collect()
        } else {
            entry.name().chars().collect()
        };
        if !glob_match(seg, &name) {
            continue;
        }
        if rest.is_empty() {
            out.push(entry);
        } else if entry.isDirectory() {
            glob_walk(&entry, rest, fold, out);
        }
    }
}

/// Whether `name` matches the one-segment pattern `pat`.
fn glob_match(pat: &[char], name: &[char]) -> bool {
    let Some((&p, pat_rest)) = pat.split_first() else {
        return name.is_empty();
    };
    match p {
        '*' => (0..=name.len()).any(|i| glob_match(pat_rest, &name[i..])),
        '?' => !name.is_empty() && glob_match(pat_rest, &name[1..]),
        '[' => match (class_end(pat), name.split_first()) {
            (Some(end), Some((&c, name_rest))) => {
                class_holds(&pat[1..end], c) && glob_match(&pat[end + 1..], name_rest)
            }
            (Some(_), None) => false,
            // an unclosed bracket is an ordinary character
            (None, _) => name.first() == Some(&'[') && glob_match(pat_rest, &name[1..]),
        },
        _ => name.first() == Some(&p) && glob_match(pat_rest, &name[1..]),
    }
}

/// Index of the `]` closing the class that opens at `pat[0]`; a `]` first in the class is literal.
fn class_end(pat: &[char]) -> Option<usize> {
    let first = if matches!(pat.get(1), Some('!' | '^')) {
        2
    } else {
        1
    };
    (first + 1..pat.len()).find(|&i| pat[i] == ']')
}

/// Whether `c` belongs to the class body `body` (the text between the brackets).
fn class_holds(body: &[char], c: char) -> bool {
    let (negated, items) = match body.split_first() {
        Some((&('!' | '^'), rest)) => (true, rest),
        _ => (false, body),
    };
    let mut hit = false;
    let mut i = 0;
    while i < items.len() {
        if i + 2 < items.len() && items[i + 1] == '-' {
            hit |= (items[i]..=items[i + 2]).contains(&c);
            i += 3;
        } else {
            hit |= items[i] == c;
            i += 1;
        }
    }
    hit != negated
}

#[cfg(test)]
mod tests {
    use super::UPath;
    use super::glob_match;
    use super::glob_walk;

    #[test]
    fn a_listing_folds_case_only_when_asked() {
        let tmp = tempfile::tempdir().unwrap();
        let root = UPath::from(tmp.path());
        root.join("Mixed.TXT").write_text("x").unwrap();
        let hits = |pattern: &str, fold: bool| {
            let segs = vec![pattern.chars().collect::<Vec<char>>()];
            let mut out = Vec::new();
            glob_walk(&root, &segs, fold, &mut out);
            out.len()
        };
        assert_eq!(hits("mixed.txt", true), 1);
        assert_eq!(hits("mixed.txt", false), 0);
        assert_eq!(hits("Mixed.TXT", false), 1);
        assert_eq!(hits("m*.t?t", true), 1);
        assert_eq!(hits("m*.t?t", false), 0);
    }

    fn m(pat: &str, name: &str) -> bool {
        let (p, n): (Vec<char>, Vec<char>) = (pat.chars().collect(), name.chars().collect());
        glob_match(&p, &n)
    }

    #[test]
    fn glob_segments_match_like_fnmatch() {
        assert!(m("*.rs", "lib.rs"));
        assert!(m("*", ""));
        assert!(!m("*.rs", "lib.rss"));
        assert!(m("a?c", "abc"));
        assert!(!m("a?c", "ac"));
        assert!(m("[a-c]x", "bx"));
        assert!(!m("[!a-c]x", "bx"));
        assert!(m("[!a-c]x", "dx"));
        assert!(m("[]]", "]"));
        assert!(m("x[", "x["));
        assert!(m("*a*b*", "xxaxxbxx"));
        assert!(!m("[a-c]", ""));
    }
}
