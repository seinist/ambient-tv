import json
from pathlib import Path
import unittest
from validate_core_device_matrix import selection, artifact_name, jit_release_proof

class DeviceValidationTests(unittest.TestCase):
    def setUp(self):
        self.catalog=json.loads((Path(__file__).resolve().parents[1]/"cores/cores.json").read_text())
    def test_all_abis_and_jit_selection(self):
        for abi in self.catalog["abis"]:
            targets=selection(self.catalog,abi)
            self.assertEqual(len(targets),sum(abi in c.get("abis",self.catalog["abis"]) for c in self.catalog["cores"]))
            for profiles in targets.values():
                self.assertEqual(profiles,["baseline","optimized","optimized-a57"] if abi=="arm64-v8a" else ["baseline","optimized"])
        targets=selection(self.catalog,"arm64-v8a","citra2018,yabause",True)
        self.assertIn("citra-arm64-jit",targets["citra2018"])
        self.assertIn("yabause-arm64-jit",targets["yabause"])
        self.assertEqual(artifact_name("mgba","arm64-v8a","baseline"),"core-mgba-arm64-v8a")
        self.assertEqual(artifact_name("mgba","arm64-v8a","optimized"),"candidate-optimized-mgba-arm64-v8a")
        for value in ("mgba,mgba","unknown","mgba,"):
            with self.assertRaises(ValueError):
                selection(self.catalog,"arm64-v8a",value)

    def test_jit_publication_requires_exact_complete_device_proof(self):
        from copy import deepcopy
        profile = "citra-arm64-jit"
        summary = dict(source_sha="a"*40, device_run_id="123", jit_run_id="456",
                       abi="arm64-v8a", complete=True, results={"citra2018": {
                           "status":"pass", "state_validation":"verified", "profiles":[profile],
                           "comparison":{"identity":{"core":"citra2018","abi":"arm64-v8a"},
                                         "correctness_verified":True, "page_size":16384, "app_fixture_sha256":"e"*64,
                                         "warmup_frames":300,"measured_frames":1800,
                                         "performance_acceptance":{"verified":True},
                                         "output_correctness":{profile:{"jit_counters":{"native_ticks_events":8,"jit_runs":8,"fastmem_mapped":1,"compiled_blocks":4,"fastmem_blocks":2,"fastmem_direct_reads":64,"fastmem_direct_writes":32}}},
                                         "profiles":{profile:{"binary_sha256":"b"*64,
                                                              "runs":[{"build_report_sha256":"d"*64} for _ in range(3)]}}}}})
        summary["app_process"] = {"citra2018":{"verified":True,"binary_sha256":"b"*64,
                                   "page_size":16384,"frames":20,"source_sha":"a"*40,"fixture_sha256":"e"*64,
                                   "non_debuggable":True,"input_frames":2100,"audio_frames":1000,"nonzero_audio_frames":500,
                                   "apk_sha256":"f"*64,"test_apk_sha256":"1"*64}}
        proof = jit_release_proof(summary, "a"*40, "123", profile)
        broken = deepcopy(summary)
        broken["app_process"]["citra2018"]["binary_sha256"] = "0"*64
        with self.assertRaisesRegex(ValueError,"app-process"):
            jit_release_proof(broken, "a"*40, "123", profile)
        self.assertEqual(proof["binary_sha256"], "b"*64)
        self.assertEqual(proof["jit_run_id"], "456")
        self.assertEqual(proof["build_report_sha256"], "d"*64)
        broken = deepcopy(summary)
        broken["results"]["citra2018"]["comparison"]["profiles"][profile]["runs"][0]["build_report_sha256"] = "e"*64
        with self.assertRaises(ValueError):
            jit_release_proof(broken, "a"*40, "123", profile)
        for key, value in (("complete", False), ("jit_run_id", ""), ("source_sha", "c"*40)):
            broken = deepcopy(summary)
            broken[key] = value
            with self.assertRaises(ValueError):
                jit_release_proof(broken, "a"*40, "123", profile)
        broken = deepcopy(summary)
        broken["results"]["citra2018"]["state_validation"] = "limited"
        with self.assertRaises(ValueError):
            jit_release_proof(broken, "a"*40, "123", profile)

    def test_jit_rejects_wrong_page_size_or_inactive_native_execution(self):
        profile = "yabause-arm64-jit"
        comparison = {"identity":{"core":"yabause","abi":"arm64-v8a"},
                      "correctness_verified":True,"page_size":4096,
                      "performance_acceptance":{"verified":True},
                      "output_correctness":{profile:{"jit_counters":{}}}}
        summary = dict(source_sha="a"*40,device_run_id="1",jit_run_id="2",abi="arm64-v8a",
                       complete=True,results={"yabause":{"status":"pass","state_validation":"verified",
                       "profiles":[profile],"comparison":comparison}})
        with self.assertRaisesRegex(ValueError,"16 KiB"):
            jit_release_proof(summary,"a"*40,"1",profile)
        comparison["page_size"]=16384
        with self.assertRaisesRegex(ValueError,"active JIT"):
            jit_release_proof(summary,"a"*40,"1",profile)

    def test_app_fixture_digest_changes_on_any_input_or_device(self):
        from validate_core_device_matrix import app_fixture_digest
        identity = dict(content_sha256="a"*64,input_sha256="b"*64,settings_sha256="c"*64)
        digest = app_fixture_digest({"game.rom":"a"*64},{"bios.bin":"d"*64},identity,"device-a")
        for changed in ("content_sha256","input_sha256","settings_sha256"):
            self.assertNotEqual(digest,app_fixture_digest({"game.rom":"a"*64},{"bios.bin":"d"*64},
                                                         dict(identity,**{changed:"e"*64}),"device-a"))
        self.assertNotEqual(digest,app_fixture_digest({"game.rom":"a"*64},{"bios.bin":"d"*64},identity,"device-b"))
        self.assertNotEqual(digest,app_fixture_digest({"game.rom":"a"*64},{"bios.bin":"e"*64},identity,"device-a"))
