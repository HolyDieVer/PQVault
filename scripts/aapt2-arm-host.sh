#!/usr/bin/env bash
set -euo pipefail
task_root="$(cd "$(dirname "$0")/.." && pwd)"
exec qemu-x86_64 -U LD_PRELOAD \
    "$task_root/.tools/x86_64/usr/lib/ld-linux-x86-64.so.2" \
    --library-path "$task_root/.tools/x86_64/usr/lib" \
    "$task_root/.tools/sdk/build-tools/35.0.0/aapt2" "$@"
