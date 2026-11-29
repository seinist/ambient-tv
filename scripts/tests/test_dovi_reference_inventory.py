import importlib.util
from pathlib import Path
import unittest

spec=importlib.util.spec_from_file_location("audit",Path(__file__).resolve().parents[1]/"audit_dovi_reference.py")
audit=importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)

def rpu(kind):
    data=bytes((25,kind<<2,0x55,0x22))
    data+=audit.crc32_mpeg(data[1:]).to_bytes(4,"big")+b"\x80"
    escaped=bytearray()
    zeros=0
    for b in data:
        if zeros>=2 and b<=3:
            escaped.append(3);zeros=0
        escaped.append(b)
        zeros=zeros+1 if b==0 else 0
    return b"\x00\x00\x00\x01\x7c\x01"+escaped

picture=b"\x00\x00\x01\x26\x01\x80"

class RpuInventory(unittest.TestCase):
    def test_type2_only_is_not_type3(self):
        r=audit.inventory(picture+rpu(2)+picture+rpu(2))
        self.assertEqual(r["rpu_types"],{2:2})
        self.assertEqual(r["type3_status"],"not_observed")

    def test_pair_and_orphan(self):
        r=audit.inventory(picture+rpu(2)+rpu(3)+picture+rpu(3))
        self.assertEqual(r["rpu_types"],{2:1,3:2})
        self.assertEqual(r["type3_pairs"][0]["primary"]["picture"],0)
        self.assertIsNone(r["type3_pairs"][1]["primary"])

    def test_invalid_crc(self):
        damaged=bytearray(rpu(3))
        damaged[-2]^=1
        r=audit.inventory(picture+rpu(2)+damaged)
        self.assertEqual(r["invalid_rpus"],1)
        self.assertEqual(r["rpu_types"],{2:1})

    def test_ordered_rpu_digest(self):
        first=audit.inventory(picture+rpu(2)+rpu(3))
        same=audit.inventory(picture+rpu(2)[1:]+rpu(3)[1:])
        reversed_order=audit.inventory(picture+rpu(3)+rpu(2))
        self.assertEqual(first["ordered_rpu_sha256"],same["ordered_rpu_sha256"])
        self.assertEqual(first["rpu_types"],reversed_order["rpu_types"])
        self.assertNotEqual(first["ordered_rpu_sha256"],reversed_order["ordered_rpu_sha256"])

    def test_crc_known(self):
        self.assertEqual(audit.crc32_mpeg(b"123456789"),0x0376e6e7)

if __name__=="__main__":
    unittest.main()
