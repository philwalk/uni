#!/usr/bin/env -S cargo -Zscript
---
[package]
edition = "2024"

[dependencies]
vastblue-uni = { path = "../rust", default-features = false }
---

use std::env;
use std::fs;
use uni::cli::showUsage;
use uni::upath::UPath;

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.is_empty() {
        showUsage("", &["<posix-or-native-dir> [extension]"]);
    }

    // Resolve POSIX paths cleanly across Linux, macOS, WSL, and Windows/MSYS2
    let target = UPath::new(&args[0]);
    let ext_filter = args.get(1).map(|s| s.trim_start_matches('.'));

    let entries = match fs::read_dir(&target) {
        Ok(rd) => rd,
        Err(err) => {
            showUsage(&format!("failed to read '{}': {err}", target.display()), &[]);
        }
    };

    let mut count = 0usize;
    let mut total_bytes = 0u64;

    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }

        if let Some(wanted) = ext_filter {
            let matches = path
                .extension()
                .and_then(|e| e.to_str())
                .is_some_and(|e| e.eq_ignore_ascii_case(wanted));
            if !matches {
                continue;
            }
        }

        if let Ok(meta) = entry.metadata() {
            count += 1;
            total_bytes += meta.len();
            println!("{:>10}  {}", meta.len(), path.display());
        }
    }

    println!("---");
    println!(
        "{} file(s), {:.2} KB total in {}",
        count,
        total_bytes as f64 / 1024.0,
        target.display()
    );
}
