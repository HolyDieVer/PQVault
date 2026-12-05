#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cargo build --locked -p pqvault-ffi
mkdir -p target/jni-smoke
python3 scripts/jni-fixtures.py
javac -d target/jni-smoke tests/jni/org/pqvault/app/NativeBridge.java tests/jni/org/pqvault/app/NativeSmoke.java
java -Djava.library.path=target/debug -cp target/jni-smoke org.pqvault.app.NativeSmoke
