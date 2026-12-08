#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ $# -gt 1 || ( $# -eq 1 && "$1" != --coverage ) ]]; then
    echo "Usage: bash scripts/check.sh [--coverage]" >&2
    exit 2
fi
cargo fmt --all -- --check
cargo clippy --locked --workspace --all-targets -- -D warnings
if [[ "${1:-}" == --coverage ]]; then
    mkdir -p target/sonar
    cargo llvm-cov --locked --workspace --lcov --output-path target/sonar/rust.lcov
else
    cargo test --locked --workspace
fi
bash scripts/jni-smoke.sh
