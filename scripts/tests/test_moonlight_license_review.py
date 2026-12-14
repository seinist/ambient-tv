import json
from pathlib import Path
import tempfile
import unittest
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import moonlight_license_review as review


class LicenseReviewTest(unittest.TestCase):
    def test_detects_actual_restricted_dependencies_and_missing_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "poms").mkdir()
            (root / "poms/test.pom").write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0"><licenses><license>'
                '<name>Example</name><url>https://example.org/license</url>'
                '</license></licenses></project>')
            (root / "resolved-dependencies.json").write_text(json.dumps({
                "components": ["com.github.junrar:junrar:8.1.2", "com.google.android.gms:play-services-cronet:18.1.1"],
                "externalArtifacts": [], "missingPoms": ["missing:test:1"],
                "poms": [{"component": "example:test:1", "file": "poms/test.pom"}]}))
            result = review.review(root)
            self.assertEqual(result["publication_clearance"], "not_established")
            self.assertEqual({x["id"] for x in result["findings"]},
                             {"unrar-restriction", "google-play-services", "combined-source"})
            self.assertEqual(result["missing_poms"], ["missing:test:1"])
            self.assertEqual(result["pom_license_candidates"][0]["declared_licenses"][0]["name"], "Example")

    def test_absence_of_known_dependencies_does_not_grant_clearance(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "resolved-dependencies.json").write_text(json.dumps({
                "components": [], "externalArtifacts": [], "missingPoms": [], "poms": []}))
            result = review.review(root)
            self.assertEqual(result["publication_clearance"], "not_established")
            self.assertEqual([x["id"] for x in result["findings"]], ["combined-source"])
