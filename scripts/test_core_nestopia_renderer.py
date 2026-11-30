"""Nestopia renderer recreation must not dereference a failed filter."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""
#include <cassert>
struct Output {
    static bool lock;
    static unsigned calls;
    static bool lockCallback(Output&) { ++calls; return lock; }
};
bool Output::lock;
unsigned Output::calls;
struct Filter { unsigned calls; void Blit() { ++calls; } };
struct Renderer {
    Filter *filter;
    Filter replacement;
    bool fail;
    struct { bool update; } state;
    unsigned updates;
    void UpdateFilter(int) { ++updates; filter=fail?nullptr:&replacement; }
    void Blit(Output& output,int input) {
        if(filter) {
"""
HARNESS = r"""
            filter->Blit();
        }
    }
};
int main(){
    for(unsigned i=0;i<16;++i){
        Filter original{};
        Renderer r{};
        r.filter=(i&1)?&original:nullptr;
        r.state.update=i&2; r.fail=i&4; Output::lock=i&8;
        Output::calls=0;
        Output o; r.Blit(o,0);
        bool started=i&1,updated=started&&(i&2),ready=started&&(!updated||!(i&4));
        assert(r.updates==updated);
        assert(Output::calls==ready);
        assert(original.calls==unsigned(ready&&!updated&&Output::lock));
        assert(r.replacement.calls==unsigned(ready&&updated&&Output::lock));
    }
}
"""


class NestopiaRendererTest(unittest.TestCase):
    def test_native(self):
        path, old, new = next(p for p in PATCHES["nestopia"]
                              if p[0] == "source/core/NstVideoRenderer.cpp")
        self.assertTrue(remaining_compatibility_patch("nestopia",path,old))
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"renderer.cpp"
            path.write_text(PREAMBLE+new+"\n"+HARNESS)
            binary=path.with_suffix("")
            subprocess.run([cxx,"-std=c++11","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)


if __name__ == "__main__":
    unittest.main()
