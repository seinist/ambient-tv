import sys
from pathlib import Path
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import verify_dovi_external_rules as rules

class RuleEvidenceTests(unittest.TestCase):
    def test_synthetic_policy_identification_not_qualification(self):
        for kind,(e,m) in rules.WIDTHS.items():
            bias=(1<<(e-1))-1
            words=[(sign<<(e+m))|(exp<<m)|mant for sign in (0,1)
                   for exp in (0,1,(1<<e)-2,(1<<e)-1) for mant in (0,1)]
            values=[(w,rules.decode(w,kind,bias,True,True,True)) for w in words]
            # Exact rational strings preserve powers of two.
            values=[(w,str(v) if v is not None else None) for w,v in values]
            result=rules.unique_policy(kind,values)
            self.assertEqual(result,{"bias":bias,"subnormal":True,"implicit_one":True,"reserve_max_exp":True})
            with self.assertRaises(ValueError):
                rules.unique_policy(kind,values[:4])

    def test_bit_ranges(self):
        raw=bytes((25,8,0,0x55,0xa0))+b"\0"*5
        self.assertEqual(rules.bits(raw,32,4),10)
        with self.assertRaises(ValueError):
            rules.bits(raw,39,2)
        with self.assertRaises(ValueError):
            rules.bits(raw,0,8)

    def test_no_evidence(self):
        with self.assertRaises(ValueError):
            rules.verify({"source_sha256":"a","invalid_rpus":0,"type3_pairs":[]},{},
                         {"source_sha256":"a","reference_tool":"external","reference_version":"1"})

if __name__=="__main__":
    unittest.main()
