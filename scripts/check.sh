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
    source <(cargo llvm-cov show-env --export-prefix)
    cargo llvm-cov clean --workspace
    cargo test --locked --workspace
    bash scripts/jni-smoke.sh
    cargo llvm-cov report --lcov --output-path target/sonar/rust.lcov
    if [[ -n "${GITHUB_ENV:-}" ]]; then
        printf 'LLVM_PROFILE_FILE=%s\n' "$LLVM_PROFILE_FILE" >> "$GITHUB_ENV"
    fi
else
    cargo test --locked --workspace
    bash scripts/jni-smoke.sh
fi
