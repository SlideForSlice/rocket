#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

[ "${1:-}" != --release ] || export ROCKET_RELEASE=1

./build-agent.sh
RUSTFLAGS="--remap-path-prefix=$HOME=/home" cargo build --release --manifest-path core/Cargo.toml
rm -rf build/python build/wheel
"${PYTHON:-python3}" -m pip wheel --no-deps --wheel-dir build/wheel ./python
ls -l build/wheel
