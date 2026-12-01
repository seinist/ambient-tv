"""Include the canonical UI benchmark tests in the existing PR-checks discovery."""
import sys
from pathlib import Path


def load_tests(loader, tests, pattern):
    # The canonical test modules sit alongside their executable scripts. Keep a single
    # suite and let both the documented standalone command and CI run those same tests.
    scripts = str(Path(__file__).resolve().parents[1])
    added = scripts not in sys.path
    if added:
        sys.path.insert(0, scripts)
    try:
        tests.addTests(loader.loadTestsFromNames((
            "test_ui_performance_ab",
            "test_capture_ui_performance_ab",
            "test_ui_benchmark_matrix",
        )))
        return tests
    finally:
        if added:
            sys.path.remove(scripts)
