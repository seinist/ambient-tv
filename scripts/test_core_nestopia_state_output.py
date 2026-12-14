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

ORIGINAL_SERIALIZE = r"""bool retro_serialize(void *data, size_t size)
{
   std::stringstream ss;
   if (machine->SaveState(ss, Api::Machine::NO_COMPRESSION))
      return false;

   std::string state = ss.str();
   if (state.size() + tracked_input_state_size_bytes > size)
      return false;

   std::copy(state.begin(), state.end(), reinterpret_cast<char*>(data));

   /* The footer follows the stream. Its last four bytes are reserved, and
      the stream shrinks once the power-on window closes, so everything
      after the tracked input is zeroed rather than left as it was.
   */
   unsigned char *footer = reinterpret_cast<unsigned char*>(data) + state.size();
   memcpy(footer, tstate, 4);
   footer[4] = (unsigned char)cur_x;
   footer[5] = (unsigned char)cur_y;
   footer[6] = prevL;
   footer[7] = prevR;
   memset(footer + 8, 0, size - state.size() - 8);

   return true;
}"""
SERIALIZE_STUB = r"""
#include <cstddef>
static const size_t tracked_input_state_size_bytes=12;
static unsigned char tstate[4]={3,4,5,6};
static int cur_x=255,cur_y=12;
static bool prevL=true,prevR=false;
namespace Api { struct Machine { enum { NO_COMPRESSION }; }; }
static unsigned count=0;
static bool fail_save=false;
struct Machine {
    int SaveState(std::ostream& out,int){
        const char head[8]={'N','S','T',26,0,0,0,0};out.write(head,8);
        for(unsigned i=0;i<count;++i)out.put((char)(i*13));
        out.seekp(4);char length[4];for(unsigned i=0;i<4;i++)length[i]=(char)(count>>(i*8));out.write(length,4);out.seekp(0,std::ios::end);
        return fail_save?1:0;
    }
};
static Machine m,*machine=&m;
"""
SERIALIZE_HARNESS = r"""
int main(){
    unsigned checks=0;
    for(count=0;count<257;++count)for(int delta=-16;delta<=16;++delta){
        const size_t size=20+count+delta;
        std::vector<unsigned char> data(size+32,0x55);
        for(unsigned fail=0;fail<2;++fail){
            fail_save=fail;
            std::fill(data.begin(),data.end(),0x55);
            bool result=retro_serialize(&data[16],size);
            assert(result==(!fail&&delta>=0));
            for(unsigned i=0;i<16;++i)assert(data[i]==0x55&&data[size+16+i]==0x55);
            if(result){
                std::stringstream ref;m.SaveState(ref,0);std::string state=ref.str();
                assert(state.size()==count+8&&!memcmp(&data[16],state.data(),state.size()));
                const unsigned char expected[8]={3,4,5,6,255,12,1,0};
                assert(!memcmp(&data[16+state.size()],expected,8));
                for(size_t i=16+state.size()+8;i<16+size;++i)assert(data[i]==0);
            }
            ++checks;
        }
    }
    fail_save=false;
    unsigned char a[64];memset(a,0x55,sizeof(a));
    assert(!retro_serialize(0,sizeof(a)));machine=0;assert(!retro_serialize(a,sizeof(a)));machine=&m;
    assert(!retro_serialize(a,0));assert(!retro_serialize(a,(size_t)-1));
    for(unsigned i=0;i<64;i++)assert(a[i]==0x55);
    printf("%u serialization/footer cases passed\n",checks);
}
"""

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

    def test_serialization_footer(self):
        patches = PATCHES["nestopia"]
        _, old, new = next(p for p in patches if "class AmbientNestopiaStateOutput" in p[2])
        start = new.index("/* SaveState backpatches")
        end = new.index("\n\n"+old, start)
        helper = new[start:end]
        source = ORIGINAL_SERIALIZE
        applied = 0
        for path, anchor, replacement in patches:
            if path == "libretro/libretro.cpp" and anchor in source:
                self.assertEqual(source.count(anchor), 1)
                source = source.replace(anchor, replacement)
                applied += 1
        self.assertEqual(applied, 5)
        cxx = shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"state_footer.cpp"
            path.write_text(PREAMBLE+helper+"\n"+SERIALIZE_STUB+source+SERIALIZE_HARNESS)
            subprocess.run([cxx,"-std=c++98","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
