"""Check Handy bounded content detection and cartridge bank initialization."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PREAMBLE = "#include <stdint.h>\n#include <stddef.h>\n#include <stdio.h>\n#include <string.h>\n#include <assert.h>\n#include <vector>\ntypedef uint8_t UBYTE;\ntypedef uint16_t UWORD;\ntypedef uint32_t ULONG;\n#define DEFAULT_CART_CONTENTS 255\n#define DEFAULT_RAM_CONTENTS 255\n#define FALSE 0\n#define TRUE 1\n#define RETRO_LOG_ERROR 0\n#define CART_NO_ROTATE 0\n#define CART_ROTATE_LEFT 1\n#define CART_ROTATE_RIGHT 2\n#define EPYX_HEADER_OLD 512\n#define EPYX_HEADER_NEW 410\n#define LSS_VERSION_OLD \"LSS2\"\nenum {HANDY_FILETYPE_LNX,HANDY_FILETYPE_HOMEBREW,HANDY_FILETYPE_SNAPSHOT,HANDY_FILETYPE_ILLEGAL,HANDY_FILETYPE_RAW};\nenum CTYPE {UNUSED,C64K,C128K,C256K,C512K,C1024K};\nenum EMMODE {bank0,bank1};\nstatic ULONG gCPUBootAddress;\nstatic void handy_log(int,const char*,...){}\nstatic ULONG crc32(ULONG,const UBYTE*,ULONG){return 0;}\nstruct LYNX_HEADER {UBYTE magic[4]; UWORD page_size_bank0,page_size_bank1,version; UBYTE cartname[32],manufname[16],rotation,aud_bits,eeprom,spare[3];};\nstatic_assert(sizeof(LYNX_HEADER)==64,\"header size\");\nstruct LYNX_DB {ULONG crc32; const char *name; ULONG filesize; UWORD bank0,bank1; UBYTE rotation,audin,eeprom;};\nstatic const LYNX_DB lynxDB[]={{0,nullptr,0,0,0,0,0,0}};\nstruct CCart {\n ULONG mWriteEnableBank0,mWriteEnableBank1,mCartRAM,mMaskBank0,mMaskBank1;\n UBYTE mEEPROMType;\n EMMODE mBank;\n UBYTE *mCartBank0,*mCartBank1,*mCartBank0A,*mCartBank1A;\n char mName[33],mManufacturer[17];\n ULONG mRotation;\n bool mAudinFlag;\n int mHeaderLess;\n ULONG mShiftCount0,mCountMask0,mShiftCount1,mCountMask1,mCRC32;\n CCart(const UBYTE*,ULONG);\n ~CCart(){delete[] mCartBank0;delete[] mCartBank1;delete[] mCartBank0A;delete[] mCartBank1A;}\n};\n"
HARNESS = "static ULONG rng=0x9e3779b9u;\nstatic ULONG rnd(){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng;}\nstatic unsigned capacity(unsigned p){return p==0x100||p==0x200||p==0x400||p==0x800?p*256:0;}\nstatic uint64_t compared;\nstatic void check_bank(const UBYTE *actual,unsigned cap,unsigned wanted,const std::vector<UBYTE>& data,size_t &pos){\n    const unsigned count=wanted?(unsigned)((data.size()-pos<cap)?data.size()-pos:cap):0;\n    for(unsigned i=0;i<cap;++i){assert(actual[i]==(i<count?data[pos+i]:255));++compared;}\n    pos+=count;\n}\nstatic void check(unsigned p0,unsigned p1,bool aud,unsigned len){\n    std::vector<UBYTE> data(64+len);LYNX_HEADER head={};memcpy(head.magic,\"LYNX\",4);\n    head.page_size_bank0=p0;head.page_size_bank1=p1;head.version=1;head.aud_bits=aud;\n    memset(head.cartname,'X',32);memset(head.manufname,'Y',16);\n    memcpy(data.data(),&head,64);for(unsigned i=64;i<data.size();++i)data[i]=rnd();\n    CCart cart(data.data(),data.size());const unsigned c0=capacity(p0),c1=capacity(p1);\n    assert(cart.mMaskBank0==(c0?c0-1:0));assert(cart.mMaskBank1==(c1?c1-1:65535));\n    assert(cart.mName[32]==0&&cart.mManufacturer[16]==0);\n    size_t pos=64;\n    check_bank(cart.mCartBank0,c0?c0:1,c0,data,pos);\n    check_bank(cart.mCartBank1,c1?c1:65536,c1,data,pos);\n    check_bank(cart.mCartBank0A,c0?c0:1,aud&&c0,data,pos);\n    check_bank(cart.mCartBank1A,c1?c1:65536,aud&&c1,data,pos);\n    assert(cart.mCartRAM==!c1);\n}\nint main(){\n    for(unsigned n=0;n<64;++n){std::vector<UBYTE> tiny(n,0);if(n>=4)memcpy(tiny.data(),\"LYNX\",4);\n      if(n>=10)memcpy(tiny.data()+6,\"BS93\",4);\n      assert(ambient_handy_content_type(tiny.data(),n)==(n>=10?HANDY_FILETYPE_HOMEBREW:n>=4?HANDY_FILETYPE_LNX:n?HANDY_FILETYPE_RAW:HANDY_FILETYPE_ILLEGAL));\n      CCart cart(tiny.data(),n);assert(cart.mMaskBank0==0&&cart.mMaskBank1==65535);assert(!cart.mHeaderLess);\n      assert(cart.mCartBank0[0]==255 && cart.mCartBank1A[65535]==255);}\n    {CCart cart(nullptr,65536);assert(cart.mMaskBank0==0&&cart.mMaskBank1==65535);}\n    {const UBYTE s[]={'L','S','S','2'};assert(ambient_handy_content_type(s,4)==HANDY_FILETYPE_SNAPSHOT);}\n    {std::vector<UBYTE> raw(128*1024,0x55);CCart cart(raw.data(),raw.size());assert(cart.mMaskBank0==raw.size()-1);assert(!memcmp(cart.mCartBank0,raw.data(),raw.size()));}\n    const unsigned sizes[]={0,0x100,0x200,0x400,0x800,0xffff};\n    unsigned cases=0;\n    for(auto p0:sizes)for(auto p1:sizes)for(unsigned aud=0;aud<2;++aud){\n       unsigned total=(capacity(p0)+capacity(p1))*(aud?2:1);\n       const unsigned lengths[]={0,1,63,512,65535,total?total-1:0,total,total+1};\n       for(auto len:lengths){check(p0,p1,aud,len);++cases;}\n    }\n    printf(\"%u bank layouts, %llu bank-byte checks, 64 short headers\\n\",cases,(unsigned long long)compared);\n}\n"


class HandyCartTest(unittest.TestCase):
    def test_exact_cart_loading(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        old, new = next((old, new) for path, old, new in PATCHES["handy"]
                        if path == "lynx/system.cpp" and old.startswith("CSystem::CSystem"))
        classifier = new[:-len(old)]
        ctor = next(new for path, _, new in PATCHES["handy"] if path == "lynx/cart.cpp")
        source = PREAMBLE + classifier + ctor + HARNESS
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "cart.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
