"""Build-side PT_LOAD bounds, cross-ABI/page geometry and real ELF smoke tests."""
import contextlib
import io
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest

from check_elf_pages import (MIN_ALIGN, PROGRAM_HEADER_BATCH_BYTES, load_alignments,
                             main, stream_load_alignments)


def elf_fixture(bits, endian="<", *, offset=0, vaddr=0, filesz=128, memsz=128,
                align=MIN_ALIGN, count=1, segment_type=1):
    is64 = bits == 64
    header, entry = (64, 56) if is64 else (52, 32)
    blob = bytearray(max(256, header + entry * count))
    blob[:7] = b"\x7fELF" + bytes((2 if is64 else 1, 1 if endian == "<" else 2, 1))
    struct.pack_into(endian + "HHI", blob, 16, 3, 183 if is64 else 40, 1)
    if is64:
        struct.pack_into(endian + "Q", blob, 32, header)
        struct.pack_into(endian + "HHH", blob, 52, header, entry, count)
        struct.pack_into(endian + "IIQQQQQQ", blob, header, segment_type, 5,
                         offset, vaddr, 0, filesz, memsz, align)
    else:
        struct.pack_into(endian + "I", blob, 28, header)
        struct.pack_into(endian + "HHH", blob, 40, header, entry, count)
        struct.pack_into(endian + "IIIIIIII", blob, header, segment_type,
                         offset, vaddr, 0, filesz, memsz, 5, align)
    return blob


class CoreElfPageContractTest(unittest.TestCase):
    def test_geometry_and_extended_count(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "core.so"
            for bits in (32, 64):
                for endian in ("<", ">"):
                    def parse(**kwargs):
                        path.write_bytes(elf_fixture(bits, endian, **kwargs))
                        return load_alignments(path)
                    ceiling = ((1 << (63 if bits == 64 else 32)) - 1) & -MIN_ALIGN
                    self.assertEqual(parse(), [MIN_ALIGN])
                    self.assertEqual(parse(filesz=0), [MIN_ALIGN])
                    self.assertEqual(parse(filesz=0, memsz=0), [])
                    self.assertEqual(parse(segment_type=2), [])
                    self.assertEqual(parse(filesz=0, vaddr=ceiling-MIN_ALIGN,
                                           memsz=MIN_ALIGN), [MIN_ALIGN])
                    self.assertEqual(parse(align=4096), [4096])
                    for kwargs in (
                        dict(offset=MIN_ALIGN, filesz=0),
                        dict(filesz=257, memsz=257),
                        dict(filesz=128, memsz=127),
                        dict(offset=1, filesz=0),
                        dict(align=MIN_ALIGN+4096),
                        dict(filesz=0, vaddr=ceiling-MIN_ALIGN, memsz=MIN_ALIGN+1),
                        dict(filesz=0, vaddr=ceiling+1),
                        dict(count=65535),
                    ):
                        with self.subTest(bits=bits, endian=endian, kwargs=kwargs):
                            with self.assertRaises(ValueError):
                                parse(**kwargs)
                    if bits == 64:
                        with self.assertRaisesRegex(ValueError, "alignment/congruence"):
                            parse(align=1 << 63)

    def test_cli_fails_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "core.so"
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(main([]), 1)
                for kwargs, expected in (({}, 0), (dict(align=4096), 1),
                                         (dict(filesz=0, memsz=0), 1),
                                         (dict(offset=MIN_ALIGN, filesz=0), 1)):
                    path.write_bytes(elf_fixture(64, **kwargs))
                    self.assertEqual(main([path]), expected)
                path.write_bytes(b"not ELF")
                self.assertEqual(main([path]), 1)

    def test_real_shared_objects(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "core.c"
            source.write_text("int buffer[32768]; int core(void) { return buffer[0]; }\n")
            for page in (4096, MIN_ALIGN):
                binary = root / "core.so"
                subprocess.run([compiler, "-shared", "-fPIC",
                                f"-Wl,-z,max-page-size={page}", str(source), "-o", str(binary)],
                               check=True, capture_output=True)
                values = load_alignments(binary)
                self.assertTrue(values)
                self.assertTrue(all(value >= page for value in values))
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertEqual(main([binary]), 0 if page == MIN_ALIGN else 1)

    def test_batched_program_headers_preserve_order_and_bounded_reads(self):
        class CountingStream(io.BytesIO):
            def __init__(self, blob, chunk):
                super().__init__(blob)
                self.requests = []
                self.chunk = chunk

            def read(self, size=-1):
                self.requests.append(size)
                return super().read(min(size, self.chunk))

        for bits in (32, 64):
            header, stride = (64, 56) if bits == 64 else (52, 32)
            batch = PROGRAM_HEADER_BATCH_BYTES // stride
            for endian in ("<", ">"):
                for count in (1, batch, batch + 1, 2 * batch + 3, 65534):
                    blob = elf_fixture(bits, endian, count=count, segment_type=2)
                    expected = []
                    for index in sorted({0, min(batch - 1, count - 1), min(batch, count - 1), count - 1}):
                        alignment = MIN_ALIGN << (len(expected) % 3)
                        member = elf_fixture(bits, endian, align=alignment)
                        start = header + index * stride
                        blob[start:start + stride] = member[header:header + stride]
                        expected.append(alignment)
                    with self.subTest(bits=bits, endian=endian, count=count):
                        normal = CountingStream(blob, PROGRAM_HEADER_BATCH_BYTES)
                        self.assertEqual(stream_load_alignments(normal, "fixture"), expected)
                        self.assertEqual(len(normal.requests), 1 + (count + batch - 1) // batch)
                        self.assertLessEqual(max(normal.requests), PROGRAM_HEADER_BATCH_BYTES)
                        if count < 65534:
                            for chunk in (1, 7, 97):
                                short = CountingStream(blob, chunk)
                                self.assertEqual(stream_load_alignments(short, "fixture"), expected)
                                self.assertTrue(all(0 < n <= PROGRAM_HEADER_BATCH_BYTES for n in short.requests))
                        # An earlier valid LOAD cannot mask malformed geometry in the final batch.
                        align_offset = 48 if bits == 64 else 28
                        struct.pack_into(endian + ("Q" if bits == 64 else "I"), blob,
                                         header + (count - 1) * stride + align_offset, 24576)
                        with self.assertRaisesRegex(ValueError, "alignment/congruence"):
                            stream_load_alignments(CountingStream(blob, PROGRAM_HEADER_BATCH_BYTES), "fixture")

    def test_program_header_short_eof_after_size_observation(self):
        class TruncatedStream(io.BytesIO):
            def __init__(self, blob, end):
                super().__init__(blob)
                self.end = end

            def read(self, size=-1):
                return super().read(min(size, max(0, self.end - self.tell()), 113))

        for bits in (32, 64):
            header, stride = (64, 56) if bits == 64 else (52, 32)
            count = PROGRAM_HEADER_BATCH_BYTES // stride + 2
            blob = elf_fixture(bits, count=count)
            for end in (header + 1, header + stride, len(blob) - 1):
                with self.subTest(bits=bits, end=end), self.assertRaisesRegex(ValueError, "truncated ELF program header|identification"):
                    stream_load_alignments(TruncatedStream(blob, end), "fixture")


if __name__ == "__main__":
    unittest.main()
