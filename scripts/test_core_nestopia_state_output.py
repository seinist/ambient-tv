"""Nestopia direct savestate output, including nested chunk backpatching."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <cassert>
#include <cstdio>
#include <cstring>
#include <sstream>
#include <limits>
#include <vector>
#include <algorithm>
"""
HARNESS = r"""static unsigned random_value=12345;
static unsigned rng(){random_value=random_value*1664525u+1013904223u;return random_value;}
static void word(std::ostream& out,unsigned n){char b[4];for(unsigned i=0;i<4;i++)b[i]=(char)(n>>(8*i));out.write(b,4);}
static void chunk(std::ostream& out,unsigned depth,unsigned seed){
    word(out,seed);word(out,0);
    const std::streampos start=out.tellp();
    char payload[97];for(unsigned i=0;i<sizeof(payload);++i)payload[i]=(char)(seed+i);
    out.write(payload,seed%sizeof(payload));out.put((char)seed);
    if(depth){chunk(out,depth-1,seed*33u+1);chunk(out,depth-1,seed*17u+9);}
    const std::streampos end=out.tellp();
    out.seekp(start-std::streamoff(4));word(out,(unsigned)(end-start));out.seekp(end);
}
int main(){
    unsigned checks=0;
    for(unsigned seed=0;seed<1024;++seed){
        std::ostringstream ref;chunk(ref,seed%4,seed);const std::string expected=ref.str();
        for(unsigned padding=0;padding<4;++padding){
            const size_t cap=expected.size()+padding;std::vector<char> mem(cap+32,'\x5a');
            AmbientNestopiaStateOutput buf(&mem[16],cap);std::ostream out(&buf);chunk(out,seed%4,seed);
            assert(out.good()&&buf.valid()&&buf.length()==expected.size());
            assert(!memcmp(&mem[16],expected.data(),expected.size()));
            for(size_t i=0;i<16;++i)assert(mem[i]=='\x5a');
            for(size_t i=16+expected.size();i<mem.size();++i)assert(mem[i]=='\x5a');
            ++checks;
        }
        for(unsigned shortfall=1;shortfall<=3;++shortfall){
            const size_t cap=expected.size()-shortfall;std::vector<char> mem(cap+32,'\x5a');
            AmbientNestopiaStateOutput buf(&mem[16],cap);std::ostream out(&buf);chunk(out,seed%4,seed);
            assert(out.good()&&!buf.valid()&&buf.length()==expected.size());
            assert(!memcmp(&mem[16],expected.data(),cap));
            out.seekp(0);out.put('x');assert(out.good()&&!buf.valid());
            for(size_t i=0;i<16;++i)assert(mem[i]=='\x5a');
            for(size_t i=16+cap;i<mem.size();++i)assert(mem[i]=='\x5a');
            ++checks;
        }
    }
    for(unsigned run=0;run<256;++run){
        char mem[512];memset(mem,0x5a,sizeof(mem));AmbientNestopiaStateOutput buf(mem,sizeof(mem));
        std::ostream out(&buf);std::ostringstream ref;
        size_t extent=0;
        for(unsigned op=0;op<1000;++op){
            if(rng()%2&&extent<450){char x[32];for(unsigned i=0;i<32;++i)x[i]=(char)rng();unsigned n=rng()%32;out.write(x,n);ref.write(x,n);}
            else {unsigned pos=rng()%(extent+1);out.seekp(pos);ref.seekp(pos);}
            assert(out.good()&&ref.good()&&out.tellp()==ref.tellp());
            std::string s=ref.str();extent=s.size();assert(buf.length()==extent&&!memcmp(mem,s.data(),extent));++checks;
        }
        out.seekp(std::numeric_limits<std::streamoff>::min(),std::ios::cur);assert(!out.good()&&!buf.valid());
    }
    printf("%u checks passed\n",checks);
}"""

class NestopiaStateOutputTest(unittest.TestCase):
    def test_native(self):
        path, old, new = next(p for p in PATCHES["nestopia"]
                              if "class AmbientNestopiaStateOutput" in p[2])
        self.assertFalse(remaining_compatibility_patch("nestopia", path, old))
        start = new.index("/* SaveState backpatches")
        end = new.index("\n\n"+old, start)
        helper = new[start:end]
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"state_output.cpp"
            path.write_text(PREAMBLE+helper+"\n"+HARNESS)
            subprocess.run([cxx,"-std=c++98","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
