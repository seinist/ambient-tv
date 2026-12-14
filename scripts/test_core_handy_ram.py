"""Check Handy homebrew loading, 16-bit wrapping, reset and backup ownership."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PREAMBLE = "#include <stdint.h>\n#include <stddef.h>\n#include <string.h>\n#include <stdio.h>\n#include <assert.h>\n#include <vector>\ntypedef uint8_t UBYTE;\ntypedef uint16_t UWORD;\ntypedef uint32_t ULONG;\n#define RAM_SIZE 65536\n#define DEFAULT_RAM_CONTENTS 0xff\n#define RETRO_LOG_ERROR 0\nstatic void handy_log(int,const char*){}\nstatic ULONG gCPUBootAddress;\nstruct HOME_HEADER { UWORD jump, load_address, size; UBYTE magic[4]; };\nstatic_assert(sizeof(HOME_HEADER)==10,\"header layout\");\nstruct LSS_FILE { const UBYTE *data; size_t left; };\nstatic size_t lss_read(void *dest,size_t width,size_t count,LSS_FILE *fp){\n    const size_t n=width*count<fp->left?width*count:fp->left;\n    if(n){memcpy(dest,fp->data,n);fp->data+=n;fp->left-=n;}return n;\n}\nclass CRam {\npublic:\n    UBYTE mRamData[RAM_SIZE];\n    UBYTE *mFileData;\n    ULONG mFileSize;\n    CRam(const UBYTE*,ULONG);\n    ~CRam();\n    void Reset();\n    bool ContextLoad(LSS_FILE*);\n};\n"
CONTEXT_PREFIX = "bool CRam::ContextLoad(LSS_FILE *fp)\n{\n   char teststr[100]=\"XXXXXXXXXXXXXXXXX\";\n   if(!lss_read(teststr,sizeof(char),17,fp)) return 0;\n   if(strcmp(teststr,\"CRam::ContextSave\")!=0) return 0;\n\n"
HARNESS = "static UBYTE data[65536],expected[65536];\nstatic ULONG rng=0x9e3779b9u;\nstatic ULONG rnd(){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng;}\nstatic void check(unsigned address,unsigned size,unsigned length){\n    data[2]=address>>8;data[3]=address;data[4]=size>>8;data[5]=size;\n    memcpy(data+6,\"BS93\",4);\n    gCPUBootAddress=0;\n    CRam ram(data,length);\n    const unsigned start=(UWORD)(address-10u);\n    const unsigned count=size<length?size:length;\n    memset(expected,0,sizeof expected);\n    for(unsigned i=0;i<count;++i)expected[(start+i)&65535u]=data[i];\n    assert(gCPUBootAddress==start);\n    assert(!memcmp(expected,ram.mRamData,sizeof expected));\n    memset(ram.mRamData,0xa5,sizeof ram.mRamData);\n    ram.Reset();assert(!memcmp(expected,ram.mRamData,sizeof expected));\n}\nint main(){\n    for(auto &x:data)x=rnd();\n    for(unsigned n=0;n<10;++n){\n        std::vector<UBYTE> tiny(n,0xff);gCPUBootAddress=123;\n        CRam ram(tiny.data(),n);assert(!ram.mFileData && !ram.mFileSize);\n        for(auto v:ram.mRamData)assert(v==255);\n        assert(gCPUBootAddress==123);\n    }\n    {CRam ram(nullptr,100);assert(!ram.mFileData && !ram.mFileSize);}\n    {memset(data+6,0,4);CRam ram(data,65536);assert(!ram.mFileData && !ram.mFileSize);}\n    const unsigned addresses[]={0,1,9,10,11,0x100,0x7fff,0xfff0,0xfffe,0xffff};\n    const unsigned sizes[]={0,1,9,10,11,80,256,1024,32768,65534,65535};\n    const unsigned lengths[]={10,11,80,1000,65535,65536};\n    unsigned cases=0;\n    for(auto address:addresses)for(auto size:sizes)for(auto length:lengths){check(address,size,length);++cases;}\n    for(unsigned i=0;i<4096;++i){const unsigned address=rnd()&65535,size=rnd()&65535,length=10+rnd()%65527;check(address,size,length);++cases;}\n    // Legacy context load retires the reset backup, without leaking it.\n    {memcpy(data+6,\"BS93\",4);CRam ram(data,65536);assert(ram.mFileData);\n     std::vector<UBYTE> state(17+RAM_SIZE,0x5a);memcpy(state.data(),\"CRam::ContextSave\",17);\n     LSS_FILE fp={state.data(),state.size()};assert(ram.ContextLoad(&fp));\n     assert(!ram.mFileData && !ram.mFileSize);for(auto v:ram.mRamData)assert(v==0x5a);\n     ram.Reset();for(auto v:ram.mRamData)assert(v==255);\n     fp={state.data(),state.size()};assert(ram.ContextLoad(&fp));}\n    printf(\"%u wrapped homebrew load/reset comparisons plus truncated headers and ownership\\n\",cases);\n}\n"


class HandyRamTest(unittest.TestCase):
    def test_exact_homebrew_ram(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        ctor, context = [new for path, _, new in PATCHES["handy"] if path == "lynx/ram.cpp"]
        source = PREAMBLE + ctor + CONTEXT_PREFIX + context + "}\n" + HARNESS
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "ram.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
