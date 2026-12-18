"""Citra: the reused libretro audio buffer submits exactly the frames of the per-call allocation."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <cassert>
#include <cstdint>
#include <cstring>
#include <functional>
#include <memory>
#include <random>
#include <vector>
typedef int16_t s16;
static std::vector<s16> submitted;
namespace LibRetro { static void SubmitAudio(const int16_t* data, size_t frames) { submitted.assign(data, data + frames * 2); } }
"""

SINK = r"""
namespace NS {
class LibRetroSink {
public:
    struct Impl;
    std::unique_ptr<Impl> impl;
    LibRetroSink();
    void OnAudioSubmission(std::size_t frames);
};
IMPL
LibRetroSink::LibRetroSink() : impl(std::make_unique<Impl>()) {}
SUBMIT
}
"""

HARNESS = r"""
int main() {
  std::mt19937 rng(42);
  OldNS::LibRetroSink a; NewNS::LibRetroSink b;
  // The mixer may fill fewer frames than requested; the rest must stay silent.
  auto fill = [&](s16* out, std::size_t frames, unsigned seed) {
    std::mt19937 local(seed);
    std::size_t filled = local() % (frames + 1);
    for (std::size_t i = 0; i < filled * 2; ++i) out[i] = (s16)local();
  };
  for (int round = 0; round < 20000; ++round) {
    unsigned seed = rng();
    std::size_t frames = rng() % 4097;
    a.impl->cb = [&](s16* out, std::size_t n) { fill(out, n, seed); };
    b.impl->cb = [&](s16* out, std::size_t n) { fill(out, n, seed); };
    a.OnAudioSubmission(frames); std::vector<s16> first = submitted;
    b.OnAudioSubmission(frames);
    assert(first == submitted);
  }
  return 0;
}
"""


class CitraAudioSinkTest(unittest.TestCase):
    def test_reused_buffer_submits_identical_frames(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        (p1, impl_old, impl_new), (p2, submit_old, submit_new) = PATCHES["citra"]
        self.assertEqual((p1, p2), ("src/audio_core/libretro_sink.cpp", "src/audio_core/libretro_sink.cpp"))
        source = PRELUDE
        source += SINK.replace("NS", "OldNS").replace("IMPL", impl_old).replace("SUBMIT", submit_old)
        source += SINK.replace("NS", "NewNS").replace("IMPL", impl_new).replace("SUBMIT", submit_new)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "sink.cpp"
            binary = Path(directory) / "sink"
            src.write_text(source)
            for flags in (["-O0"], ["-O2"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
