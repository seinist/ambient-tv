import importlib.util
from pathlib import Path
import tempfile
import unittest

spec=importlib.util.spec_from_file_location("qualification",Path(__file__).resolve().parents[1]/"verify_ahb_field_qualification.py")
qualification=importlib.util.module_from_spec(spec)
spec.loader.exec_module(qualification)


class QualificationTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name)
        for parity in ("T","B"):
            stem=f"h264-{parity}"
            rows=[f"{i*40000} {parity} {'a'*64}" for i in range(375)]
            (self.root/f"{stem}.reference.txt").write_text("ambient-ahb-fields-v1 1920 1080 375\n"+"\n".join(rows)+"\n")
            (self.root/f"{stem}.fixture.sha256").write_text("a"*64+"  fixture.mp4\n")
            for rate in (25,50):
                name=f"{stem}-{rate}"
                (self.root/f"{name}.txt").write_text("RENDERER MATRIX CASE PASSED\n")
                log=["Ambient woven audit identity: test/firmware/build|c2.test.avc|h264|1920x1080"]
                log += [f"Ambient AHB woven field verified at {i*40000} us ({parity})" for i in range(300)]
                (self.root/f"{name}.native.txt").write_text("\n".join(log))

    def test_candidate(self):
        report=qualification.verify(self.root,"h264")
        self.assertEqual(report["status"],"reference_matrix_passed_manual_review_required")
        self.assertEqual(report["field_output_pts"],0)
        self.assertEqual(len(report["cases"]),4)

    def test_separate_candidate_requires_real_half_height_evidence(self):
        with self.assertRaises(ValueError):
            qualification.verify(self.root,"h264","separate")
        for p in self.root.glob("*.native.txt"):
            p.write_text(p.read_text().replace("woven field verified","separate field weave verified") +
                         "\nAmbient AHB GPU import submitted: nv12 1920x540 (audit GPU readback)")
        report=qualification.verify(self.root,"h264","separate")
        self.assertEqual(report["field_output_pts"],3)
        self.assertEqual(report["output_height"],1080)
        p=self.root/"h264-T-25.native.txt"
        p.write_text(p.read_text().replace("1920x540","1920x1080"))
        with self.assertRaises(ValueError):
            qualification.verify(self.root,"h264","separate")

    def test_mismatch(self):
        p=self.root/"h264-T-25.native.txt"
        p.write_text(p.read_text()+"\nAmbient AHB woven field reference mismatch at 40000 us")
        with self.assertRaises(ValueError):
            qualification.verify(self.root,"h264")

    def test_discontinuous(self):
        p=self.root/"h264-T-25.native.txt"
        p.write_text(p.read_text().replace("Ambient AHB woven field verified at 40000 us (T)\n",""))
        with self.assertRaises(ValueError):
            qualification.verify(self.root,"h264")

    def test_changed_decoder(self):
        p=self.root/"h264-T-50.native.txt"
        p.write_text(p.read_text().replace("c2.test.avc","OMX.test.avc"))
        with self.assertRaises(ValueError):
            qualification.verify(self.root,"h264")

    def test_wrong_parity(self):
        p=self.root/"h264-B-50.native.txt"
        p.write_text(p.read_text().replace("(B)","(T)",1))
        with self.assertRaises(ValueError):
            qualification.verify(self.root,"h264")


if __name__=="__main__":
    unittest.main()
