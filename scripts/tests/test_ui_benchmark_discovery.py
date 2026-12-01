"""Include the UI A/B audit contracts in the existing scripts/tests CI discovery."""

import importlib
from pathlib import Path
import sys
import unittest


SCRIPTS = Path(__file__).resolve().parents[1]
MODULES = (
    "test_ui_benchmark_matrix",
    "test_capture_ui_performance_ab",
    "test_ui_performance_ab",
)


def load_tests(loader, standard_tests, pattern):
    """Reuse the standalone suites; do not copy cases or require a device/SDK."""
    suite = unittest.TestSuite([standard_tests])
    sys.path.insert(0, str(SCRIPTS))
    try:
        for name in MODULES:
            module = importlib.import_module(name)
            if Path(module.__file__).resolve() != SCRIPTS / f"{name}.py":
                raise RuntimeError(f"Unexpected benchmark test module: {module.__file__}")
            tests = loader.loadTestsFromModule(module)
            if tests.countTestCases() == 0:
                raise RuntimeError(f"No benchmark tests discovered in {name}")
            suite.addTests(tests)
    finally:
        sys.path.pop(0)
    return suite


if __name__ == "__main__":
    unittest.main()
