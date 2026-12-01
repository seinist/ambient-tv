#!/usr/bin/env bash
# Shared gate for core build, release and diagnostic workflows.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
shopt -s nullglob
tests=(scripts/test_core_*.py)
(( ${#tests[@]} > 0 ))
python3 -m py_compile scripts/core_*.py scripts/prepare_core_app_audit.py "${tests[@]}" scripts/check_elf_pages.py scripts/validate_core_device_matrix.py scripts/run_core_benchmark.py scripts/benchmark_core_matrix.py
# Separate processes keep test monkeypatches and fixtures isolated.
failed=0
for test in "${tests[@]}"; do
  echo "=== ${test##*/} ==="
  python3 -m unittest discover -s scripts -p "${test##*/}" || failed=1
done
python3 -m unittest discover -s scripts/tests -p "test_core_updates.py" || failed=1
python3 scripts/test_game_rewind.py || failed=1
exit "$failed"
