import importlib.util
from pathlib import Path
import tempfile
import unittest
import os
import subprocess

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
                (self.root/f"{name}.txt").write_text("RENDERER MATRIX CASE PASSED\nINSTRUMENTATION_CODE: -1\n")
                log=["Ambient woven audit identity: test/firmware/build|c2.test.avc|h264|1920x1080"]
                log += [f"Ambient AHB woven field verified at {i*40000} us ({parity})" for i in range(300)]
                (self.root/f"{name}.native.txt").write_text("\n".join(log))

    def test_disconnected_device_invalidates_previous_matrix(self):
        for suffix in ("", ".separate"):
            (self.root/f"h264{suffix}.qualification-candidate.json").write_text("{}")
        fake_bin=self.root/"bin"
        fake_bin.mkdir()
        adb=fake_bin/"adb"
        adb.write_text("#!/bin/sh\nexit 1\n")
        adb.chmod(0o755)
        env=dict(os.environ,PATH=str(fake_bin)+os.pathsep+os.environ["PATH"],
                 TEST_AHB_FIELD_QUALIFICATION_ONLY="1",AHB_QUAL_CODEC="h264",
                 AHB_QUAL_MODE="separate")
        runner=Path(__file__).resolve().parents[1]/"test_frame_transport_device.sh"
        result=subprocess.run(["bash",str(runner),"disconnected",str(self.root),str(self.root)],
                              env=env,capture_output=True,timeout=10)
        self.assertNotEqual(result.returncode,0)
        self.assertFalse(list(self.root.glob("*.qualification-candidate.json")))
        self.assertFalse(list(self.root.glob("h264-*.reference.txt")))
        self.assertFalse(list(self.root.glob("h264-*.native.txt")))
        self.assertFalse(list(self.root.glob("h264-*.fixture.sha256")))
        with self.assertRaises(FileNotFoundError):
            qualification.verify(self.root,"h264","separate")

    def test_candidate(self):
        report=qualification.verify(self.root,"h264")
        self.assertEqual(report["status"],"reference_matrix_passed_manual_review_required")
        self.assertEqual(report["field_output_pts"],0)
        self.assertEqual(len(report["cases"]),4)

    def test_terminal_result_required(self):
        marker="RENDERER MATRIX CASE PASSED\n"
        ok="INSTRUMENTATION_CODE: -1\n"
        cases=[(marker+ok,True), (marker+ok.replace("\n"," \r\n"),True),
               ("INSTRUMENTATION_RESULT: stream="+marker+ok,True),
               ("INSTRUMENTATION_RESULT: stream="+marker.replace("\n"," \t\r\n")+ok,True),
               ("NOT "+marker+ok,False),
               (marker.rstrip()+" but invalid\n"+ok,False),
               ("INSTRUMENTATION_STATUS: stream="+marker+ok,False),
               ("INSTRUMENTATION_RESULT: stream=NOT "+marker+ok,False),
               (marker+marker+ok,False),
               (marker,False), (marker+"INSTRUMENTATION_CODE: 0\n",False),
               (marker+ok+ok,False), (marker+ok+"INSTRUMENTATION_CODE: 0\n",False),
               (ok,False), (marker+ok+"FAIL: late error\n",False),
               (marker+ok+"INSTRUMENTATION_FAILED: runner\n",False),
               (marker+ok+"INSTRUMENTATION_ABORTED: process\n",False),
               (marker+ok+"INSTRUMENTATION_RESULT: shortMsg=crash\n",False)]
        # Exercise the actual runner with controlled ADB responses, including
        # all four default cases on successful output.
        fake_bin=self.root/"bin"
        fake_bin.mkdir()
        adb=fake_bin/"adb"
        adb.write_text("""#!/bin/sh
shift 2
case "$*" in
    get-state) echo device;;
    'shell pm path '*) echo package:/fake.apk;;
    'shell date '*) echo '12-01 08:00:00.000';;
    'shell am instrument '*) cat "$MOCK_RESULT"; exit "${MOCK_RC:-0}";;
    'logcat '*) echo 'Ambient AHB GPU import submitted: rgba8 3840x2160';;
esac
""")
        adb.chmod(0o755)
        for name in ("sdr24.mp4","hdr10.mp4","hlg.mp4"):
            (self.root/name).write_bytes(b"mock fixture")
        runner=Path(__file__).resolve().parents[1]/"test_frame_transport_device.sh"
        env={k:v for k,v in os.environ.items() if not k.startswith("TEST_")}
        env["PATH"]=str(fake_bin)+os.pathsep+env["PATH"]
        env["MOCK_RC"]="0"
        run=self.root/"h264-T-25.txt"
        env["MOCK_RESULT"]=str(run)
        for output,expected in cases:
            with self.subTest(output=output):
                run.write_bytes(output.encode())
                if expected:
                    self.assertEqual(len(qualification.verify(self.root,"h264")["cases"]),4)
                else:
                    with self.assertRaisesRegex(ValueError,"renderer audit failed"):
                        qualification.verify(self.root,"h264")
                result=subprocess.run(["bash",str(runner),"mock",str(self.root),str(self.root)],
                                      env=env,capture_output=True,timeout=10)
                self.assertEqual(result.returncode==0,expected,result.stderr.decode())
                self.assertEqual(b"Playback matrix passed." in result.stdout,expected)
        run.write_text(marker+ok)
        env["MOCK_RC"]="1"
        result=subprocess.run(["bash",str(runner),"mock",str(self.root),str(self.root)],
                              env=env,capture_output=True,timeout=10)
        self.assertNotEqual(result.returncode,0)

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
