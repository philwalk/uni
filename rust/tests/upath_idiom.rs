//! The `std` / `pathlib` spellings on `UPath`: construction, `std` interop, name parts,
//! joining, file operations and globbing.

#![allow(
    clippy::expect_used,
    clippy::unwrap_used,
    reason = "a failed setup should abort loudly"
)]

use std::collections::HashSet;
use std::fs;
use std::path::Path;
use std::path::PathBuf;

use uni::upath::UPath;

fn fixture() -> (tempfile::TempDir, UPath) {
    let tmp = tempfile::tempdir().expect("tempdir");
    let root = UPath::from(tmp.path());
    root.join("sub/deep").create_dir_all().expect("mkdirs");
    for f in [
        "a.rs",
        "B.txt",
        "sub/c.rs",
        "sub/deep/d.rs",
        "sub/deep/e.md",
    ] {
        root.join(f).write_text(f).expect("write");
    }
    (tmp, root)
}

fn names(v: &[UPath]) -> Vec<&str> {
    v.iter().map(UPath::name).collect()
}

#[test]
fn every_constructor_agrees() {
    let a = UPath::new("some/file.txt");
    let b: UPath = "some/file.txt".parse().unwrap();
    assert_eq!(a, b);
    assert_eq!(a, UPath::from("some/file.txt"));
    assert_eq!(a, UPath::from(String::from("some/file.txt")));
    assert_eq!(a, UPath::from(Path::new("some/file.txt")));
    assert_eq!(a, UPath::from(PathBuf::from("some/file.txt")));
    assert_eq!(a, UPath::cwd() / "some" / "file.txt");
    assert!(a.is_absolute());
    assert!(HashSet::from([a]).contains(&b));
}

#[test]
fn a_upath_goes_where_std_takes_a_path() {
    let (_tmp, root) = fixture();
    let listed = fs::read_dir(&root).expect("read_dir").count();
    assert_eq!(listed, 3);
    assert_eq!(root.read_dir().expect("deref read_dir").count(), 3);
    assert!(root.join("a.rs").metadata().expect("metadata").is_file());
    assert_eq!(PathBuf::from(&root), root.as_std_path());
    assert_eq!(format!("{root}"), root.posx());
    assert_eq!(root.display(), root.posx());
    assert!(!root.to_string().contains('\\'));
}

#[test]
fn name_parts_follow_std_and_pathlib() {
    let p = UPath::new("/tmp/archive.tar.gz");
    assert_eq!(p.file_name(), Some("archive.tar.gz"));
    assert_eq!(p.name(), "archive.tar.gz");
    assert_eq!(p.basename(), "archive.tar.gz");
    assert_eq!(p.file_stem(), Some("archive.tar"));
    assert_eq!(p.stem(), "archive.tar");
    assert_eq!(p.suffix(), ".gz");
    assert_eq!(p.dirname(), UPath::new("/tmp"));
    assert_eq!(p.with_extension("zip").name(), "archive.tar.zip");
    assert_eq!(p.with_suffix(".zip").name(), "archive.tar.zip");
    assert_eq!(p.with_extension("").name(), "archive.tar");
    assert_eq!(p.with_stem("x").name(), "x.gz");
    assert_eq!(
        p.with_name("other").as_posix(),
        UPath::new("/tmp/other").as_posix()
    );

    let dot = UPath::new("/tmp/.gitignore");
    assert_eq!(dot.file_stem(), Some(".gitignore"));
    assert_eq!(dot.suffix(), "");
}

#[test]
fn join_appends_a_relative_child_and_takes_an_absolute_one() {
    let base = UPath::new("/tmp/base");
    assert_eq!(base.join("x/y"), UPath::new("/tmp/base/x/y"));
    assert_eq!(base.joinpath("x"), &base / "x");
    assert_eq!(base.join("/tmp/elsewhere"), UPath::new("/tmp/elsewhere"));
    assert_eq!(base.join(""), base);
    assert_eq!(
        base.join("x/y")
            .relative_to(&base)
            .map(|r| r.as_str().to_owned()),
        Some("x/y".to_owned())
    );
    assert_eq!(base.relative_to(&base.join("x")), None);
}

#[test]
fn file_operations_round_trip() {
    let (_tmp, root) = fixture();
    let f = root.join("new.bin");
    assert!(!f.exists());
    f.write_bytes([1u8, 2, 3]).expect("write_bytes");
    assert!(f.is_file() && !f.is_dir() && !f.is_symlink());
    assert_eq!(f.size(), 3);
    assert_eq!(f.read().expect("read"), vec![1, 2, 3]);
    assert_eq!(f.read_bytes().expect("read_bytes"), vec![1, 2, 3]);

    let t = root.join("note.txt");
    t.touch().expect("touch");
    assert_eq!(t.size(), 0);
    t.write_text("héllo").expect("write_text");
    assert_eq!(t.read_to_string().expect("read_to_string"), "héllo");
    assert_eq!(t.read_text().expect("read_text"), "héllo");

    let copy = root.join("copy.txt");
    assert_eq!(t.copy(&copy).expect("copy"), 6);
    let moved = root.join("moved.txt");
    copy.rename(&moved).expect("rename");
    assert!(moved.is_file() && !copy.exists());
    assert!(moved.samefile(&moved.canonicalize().expect("canonicalize")));
    moved.unlink().expect("unlink");
    assert!(moved.canonicalize().is_err());

    let d = root.join("made");
    d.mkdir().expect("mkdir");
    assert!(d.mkdir().is_err());
    d.rmdir().expect("rmdir");
    root.join("sub").remove_dir_all().expect("remove_dir_all");
    assert!(!root.join("sub").exists());
}

#[test]
fn listings_and_globs() {
    let (_tmp, root) = fixture();
    assert_eq!(root.listdir(), ["a.rs", "B.txt", "sub"]);
    assert_eq!(root.iterdir().count(), 3);
    assert_eq!(names(&root.glob("*.rs")), ["a.rs"]);
    assert_eq!(names(&root.glob("sub/*.rs")), ["c.rs"]);
    assert_eq!(names(&root.glob("*/*/*.md")), ["e.md"]);
    assert_eq!(names(&root.rglob("*.rs")), ["a.rs", "c.rs", "d.rs"]);
    assert_eq!(names(&root.glob("**/[d-e].*")), ["d.rs", "e.md"]);
    assert_eq!(names(&root.glob("**")), [root.name(), "sub", "deep"]);
    assert!(root.glob("").is_empty());
    assert_eq!(root.filesTree().len(), root.pathsTree().len());
}

#[test]
fn a_bad_path_is_never_created() {
    let bad = UPath::new("nul\0byte");
    assert!(bad.isBadPath());
    assert!(bad.write_text("x").is_err() || !bad.exists());
    assert!(bad.touch().is_err());
    assert!(bad.create_dir_all().is_err());
    assert!(bad.write_bytes([0u8]).is_err());
}

#[test]
fn the_remaining_spellings_agree_with_their_twins() {
    let (_tmp, root) = fixture();
    assert_eq!(UPath::home(), UPath::new("~"));
    assert!(UPath::home().is_absolute());
    let env_home = std::env::var("HOME")
        .or_else(|_| std::env::var("USERPROFILE"))
        .expect("a home directory in the environment");
    assert_eq!(UPath::home(), UPath::new(&env_home));
    assert!(UPath::home().is_dir());
    assert_eq!(UPath::home() / "x", UPath::new("~/x"));
    assert_eq!(UPath::new("rel/x").absolute(), UPath::cwd() / "rel" / "x");
    assert_eq!(
        root.join("a.rs").with_file_name("z.rs"),
        root.join("a.rs").with_name("z.rs")
    );

    let owned = String::from("some/file.txt");
    let buf = PathBuf::from("some/file.txt");
    assert_eq!(UPath::from(&owned), UPath::from(&buf));
    assert_eq!(root.clone() / "a.rs", &root / "a.rs");
    assert!(std::process::Command::new(&root).get_program() == root.as_std_path());
    let mut sorted = vec![UPath::new("/tmp/b"), UPath::new("/tmp/a")];
    sorted.sort();
    assert_eq!(names(&sorted), ["a", "b"]);
}

#[test]
fn directory_and_file_removal_spellings() {
    let (_tmp, root) = fixture();
    let one = root.join("one");
    one.create_dir().expect("create_dir");
    assert!(one.create_dir().is_err());
    assert!(root.join("no/such/parent").create_dir().is_err());
    one.remove_dir().expect("remove_dir");
    assert!(!one.exists());

    let nested = root.join("m/n/o");
    nested.makedirs().expect("makedirs");
    nested.makedirs().expect("makedirs twice");
    let f = nested.join("f.txt");
    f.write_text("x").expect("write");
    assert!(root.join("m").remove_dir().is_err());
    f.remove_file().expect("remove_file");
    assert!(f.remove_file().is_err());
    root.join("m").rmtree().expect("rmtree");
    assert!(!root.join("m").exists());

    assert_eq!(root.filesTreeIter().count(), root.walkIter().count());
}

fn symlink(target: &UPath, link: &UPath) -> std::io::Result<()> {
    #[cfg(windows)]
    {
        if target.is_dir() {
            std::os::windows::fs::symlink_dir(target, link)
        } else {
            std::os::windows::fs::symlink_file(target, link)
        }
    }
    #[cfg(unix)]
    {
        std::os::unix::fs::symlink(target, link)
    }
}

#[test]
fn symlinks_are_seen_and_followed() {
    let (_tmp, root) = fixture();
    let (target, other) = (root.join("a.rs"), root.join("B.txt"));
    assert!(!target.samefile(&other));
    assert!(!target.samefile(&root.join("absent.rs")));

    let link = root.join("link.rs");
    // Windows refuses a symlink to an account without the privilege; elsewhere it must work.
    let made = symlink(&target, &link);
    #[cfg(windows)]
    if made.is_err() {
        return;
    }
    made.expect("symlink");
    assert!(link.is_symlink() && !target.is_symlink());
    assert!(link.is_file());
    assert!(link.samefile(&target) && !link.samefile(&other));
    assert_eq!(link.read_text().expect("read through the link"), "a.rs");
    assert_eq!(
        link.canonicalize().expect("canonicalize"),
        target.canonicalize().expect("canonicalize")
    );
    directory_links(&root);

    link.unlink().expect("unlink removes the link");
    assert!(target.is_file() && !link.exists());
}

fn directory_links(root: &UPath) {
    let before = root.rglob("*.rs").len();
    let dir_link = root.join("sublink");
    symlink(&root.join("sub"), &dir_link).expect("directory symlink");
    assert!(dir_link.is_symlink() && dir_link.is_dir());
    assert!(names(&root.glob("*")).contains(&"sublink"));
    assert_eq!(root.rglob("*.rs").len(), before);
    assert_eq!(names(&dir_link.glob("*.rs")), ["c.rs"]);
}

#[test]
fn glob_folds_case_where_the_platform_does() {
    let (_tmp, root) = fixture();
    let folds = cfg!(windows) || cfg!(target_os = "macos");
    assert_eq!(names(&root.glob("B.txt")), ["B.txt"]);
    assert_eq!(root.glob("b.TXT").len(), usize::from(folds));
    assert_eq!(root.rglob("*.RS").len(), if folds { 3 } else { 0 });
}
