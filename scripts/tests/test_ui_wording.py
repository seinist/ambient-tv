"""Guard against implementation-history wording in Android UI strings."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "app" / "src" / "main" / "res"
HISTORY = re.compile(r"\b(?:bisheriges verhalten|previous behavior|current behavior|legacy behavior|previous behaviour|current behaviour|legacy behaviour)\b", re.I)
# Deliberately target known ordinary settings, not diagnostic terms globally.
FORBIDDEN = {
    "settings_view_transition_off": re.compile(r"\(", re.I),
    "settings_projectm_unavailable": re.compile(r"native.runtime|native-runtime|fallback", re.I),
    "settings_telegram_native_missing": re.compile(r"\bbuild\b|native core|nativen monogram.kern", re.I),
    "settings_performance_auto_low_end": re.compile(r"schwach erkannt|detected as low.end", re.I),
    "svp_backend": re.compile(r"backend", re.I),
}

class UiWordingTest(unittest.TestCase):
    def test_no_developer_wording_regressions(self):
        violations = []
        checked = 0
        for locale in ("values", "values-en", "values-de"):
            for path in sorted((RES / locale).glob("*.xml")):
                for item in ET.parse(path).getroot().findall("string"):
                    name = item.get("name", "")
                    value = "".join(item.itertext()).strip()
                    checked += 1
                    # Only history references in option labels, not legitimate instructions.
                    if (len(value) <= 90 and HISTORY.search(value)) or (
                        name in FORBIDDEN and FORBIDDEN[name].search(value)
                    ):
                        violations.append(f"{path.relative_to(ROOT)}: {name}: {value}")
        self.assertGreater(checked, 0)
        self.assertFalse(violations, "\n".join(violations))

if __name__ == "__main__":
    unittest.main()
