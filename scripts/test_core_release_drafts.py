"""Leftover drafts of failed core publishes are removed; published releases and running drafts stay."""
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/core_release_drafts.sh"

RELEASES = "\n".join([
    "1\tcores-20261210-100-2",                                   # draft, run finished
    "2\tcores-20261211-200-1",                                   # draft, run still running
    "3\tcore-experiments-optimized--20261210-100-2",
    "4\tcore-experiments-optimized-a57--20261209-100-1",
    "5\tshader-packs-20261201-1-1",
])


class CoreReleaseDraftsTest(unittest.TestCase):
    def run_script(self, *args):
        with tempfile.TemporaryDirectory() as temp:
            log = Path(temp, "deleted")
            gh = Path(temp, "gh")
            gh.write_text(textwrap.dedent(f"""\
                #!/usr/bin/env bash
                case "$*" in
                  "api --paginate repos/o/r/releases?per_page=100 --jq "*) printf '%s\\n' "$RELEASES" ;;
                  "api repos/o/r/actions/runs/100 --jq .status") echo completed ;;
                  "api repos/o/r/actions/runs/200 --jq .status") echo in_progress ;;
                  "api -X DELETE repos/o/r/releases/"*) echo "${{4##*/}}" >> {log} ;;
                  *) echo "unexpected gh $*" >&2; exit 9 ;;
                esac
            """))
            gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
            env = dict(os.environ, PATH=f"{temp}:{os.environ['PATH']}", RELEASES=RELEASES)
            result = subprocess.run(["bash", str(SCRIPT), "o/r", *args], env=env, capture_output=True, text=True)
            self.assertEqual(0, result.returncode, result.stderr)
            return log.read_text().split() if log.exists() else []

    def test_orphans_of_finished_runs_only_for_that_channel(self):
        self.assertEqual(["1"], self.run_script("baseline", "orphans"))
        self.assertEqual(["3"], self.run_script("optimized", "orphans"))
        self.assertEqual(["4"], self.run_script("optimized-a57", "orphans"))

    def test_failed_run_removes_exactly_its_own_draft(self):
        self.assertEqual(["2"], self.run_script("baseline", "run", "200", "1"))
        self.assertEqual([], self.run_script("baseline", "run", "200", "2"))
        self.assertEqual([], self.run_script("optimized", "run", "200", "1"))

    def test_workflow_cleans_before_creating_and_after_failure(self):
        workflow = (ROOT / ".github/workflows/cores.yml").read_text()
        orphan = workflow.index('scripts/core_release_drafts.sh "$GITHUB_REPOSITORY" "$PROFILE" orphans')
        self.assertLess(orphan, workflow.index('gh release create "$tag" --draft'))
        self.assertIn('scripts/core_release_drafts.sh "$GITHUB_REPOSITORY" "$PROFILE" run "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT"', workflow)


if __name__ == "__main__":
    unittest.main()
