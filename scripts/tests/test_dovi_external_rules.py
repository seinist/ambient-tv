import sys
from pathlib import Path
import unittest
import math
import struct
from fractions import Fraction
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

    def test_published_widths_do_not_determine_bias(self):
        for kind,(e,m) in rules.WIDTHS.items():
            bias=(1<<(e-1))-1
            word=bias<<m
            self.assertEqual(rules.decode(word,kind,bias,True,True,True),Fraction(1))
            self.assertEqual(rules.decode(word,kind,bias+1,True,True,True),Fraction(1,2))
            # Both interpretations have exactly the published field layout;
            # only external numerical evidence can distinguish them.

    def test_standard_binary16_policy_independent_of_dolby(self):
        for word in range(65536):
            expected=struct.unpack(">e",word.to_bytes(2,"big"))[0]
            actual=rules.decode(word,3,15,True,True,True)
            if math.isfinite(expected):
                self.assertEqual(actual,Fraction(expected))
            else:
                self.assertIsNone(actual)

    def test_all_formats_remain_unqualified_without_external_evidence(self):
        # Synthetic evidence for the three compact formats must not silently
        # qualify the similarly-shaped but not explicitly IEEE-defined type 3.
        from unittest.mock import patch
        raw=bytes((25,12,0,0x55,0xa0))+b"\x00"*5
        with patch.object(rules,"unique_policy",return_value={"bias":3}):
            report={"source_sha256":"a","invalid_rpus":0,"type3_pairs":[
                {"primary":{"sha256":"primary"},"companion":{"sha256":"companion"}}]}
            oracle={"source_sha256":"a","reference_tool":"test fixture","reference_version":"1",
                "float_vectors":[{"type":k,"rpu_sha256":"companion","offset":25,
                    "word":rules.bits(raw,25,1+sum(rules.WIDTHS[k])),"value":"1"} for k in range(3)]}
            result=rules.verify(report,{"companion":raw},oracle)
            self.assertEqual(result["missing_float_types"],[3])
            self.assertFalse(result["manufacturer_conformance"])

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
