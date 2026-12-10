#!/usr/bin/env bash
# The np benchmark against NumPy: builds the Rust half, then uni.apps.NpBench measures
# NumPy | Scala | Rust on the same rows and lists every row slower than NumPy.
#   ./runNpBench.sh -check          # exit 1 when a row is slower beyond the tolerance
#   ./runNpBench.sh -rows sort      # only the rows whose label contains "sort"
# Output goes to the terminal and to bench-logs/npBench-<os>-<host>-<yyyymmdd-HHMM>.out
# (git-ignored). Run it on an otherwise idle machine: the verdict compares minimum times.
set -u
cd "$(dirname "$0")" || exit 1

os="linux"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) os="msys2" ;;
  Darwin*)              os="macos" ;;
esac
host="$(hostname -s 2>/dev/null || hostname 2>/dev/null || echo unknown)"
mkdir -p bench-logs
log="bench-logs/npBench-${os}-${host}-$(date +%Y%m%d-%H%M).out"

cargo build --release --manifest-path rust/Cargo.toml --bin bench_np || exit 1

echo "── logging to $log ──"
sbt "runMain uni.apps.NpBench $*" 2>&1 | tee >(sed 's/^\[info\] //' > "$log")
status=${PIPESTATUS[0]}
echo "── wrote $log ──"
exit "$status"
