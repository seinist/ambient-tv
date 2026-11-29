import base64
import json
from pathlib import Path
import tempfile
import unittest
from core_channel_index import encode

class ChannelIndexTest(unittest.TestCase):
    def test_exact_signed_bytes_are_preserved(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)
            raw=b'{"version":1,"tag":"cores-20261128-1-1","profile":"baseline","cores":[]}\n'
            (path/"manifest.json").write_bytes(raw)
            (path/"manifest.json.sig").write_bytes(b"sig")
            result=json.loads(encode(path,"baseline"))
            self.assertEqual(base64.b64decode(result["manifest"]),raw)
            self.assertEqual(base64.b64decode(result["signature"]),b"sig")
            with self.assertRaises(ValueError):
                encode(path,"optimized")
