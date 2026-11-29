from copy import deepcopy
import unittest
from core_verified_candidates import optimized_proof

class OptimizedProofTests(unittest.TestCase):
    def test_exact_paired_candidate(self):
        job = dict(core="mgba",abi="arm64-v8a",profile="optimized",commit="c"*40,fingerprint="f"*64)
        summary = dict(source_sha="a"*40,device_run_id="1",catalog_run_id="2",abi=job["abi"],complete=True,
                       results={"mgba":{"status":"pass","profiles":["baseline","optimized"],"state_validation":"verified",
                       "comparison":{"identity":{k:job[k] for k in ("core","abi","commit")},
                       "correctness_verified":True,"performance_acceptance":{"verified":True},"page_size":16384,
                       "profiles":{"optimized":{"binary_sha256":"b"*64,"runs":[{"build_report_sha256":"d"*64} for _ in range(3)]}}}}})
        self.assertEqual(optimized_proof(summary,"a"*40,"1",job)["binary_sha256"],"b"*64)
        for key,value in (("complete",False),("catalog_run_id",""),("source_sha","x"*40)):
            bad=deepcopy(summary);bad[key]=value
            with self.assertRaises(ValueError):
                optimized_proof(bad,"a"*40,"1",job)
        bad=deepcopy(summary);bad["results"]["mgba"]["comparison"]["performance_acceptance"]["verified"]=False
        with self.assertRaises(ValueError):
            optimized_proof(bad,"a"*40,"1",job)
