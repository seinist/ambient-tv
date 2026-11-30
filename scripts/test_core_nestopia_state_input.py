"""Read-only Nestopia savestate input preserves stream semantics without copying."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HARNESS = r"""
static unsigned random_value=12345;
static unsigned rng(){random_value=random_value*1664525u+1013904223u;return random_value;}
int main(){
    unsigned comparisons=0;
    for(unsigned length=0;length<=257;++length){
        std::string source(length+16,'\0');
        for(unsigned i=0;i<source.size();++i)source[i]=(char)rng();
        const std::string before=source;
        AmbientNestopiaStateInput buf(source.data(),length);
        std::istream direct(&buf);
        std::istringstream copied(source.substr(0,length));
        for(unsigned step=0;step<1000;++step){
            direct.clear();copied.clear();
            const int pos=(int)(rng()%(length+33))-16;
            switch(rng()%5){
            case 0: direct.seekg(pos,std::ios::beg);copied.seekg(pos,std::ios::beg);break;
            case 1: direct.seekg(pos,std::ios::cur);copied.seekg(pos,std::ios::cur);break;
            case 2: direct.seekg(pos,std::ios::end);copied.seekg(pos,std::ios::end);break;
            case 3:{
                char a[64]={0},b[64]={0};
                const unsigned n=rng()%64;
                direct.read(a,n);copied.read(b,n);
                assert(direct.gcount()==copied.gcount() && !memcmp(a,b,sizeof(a)));
                break;
            }
            default:assert(direct.peek()==copied.peek());break;
            }
            assert(direct.rdstate()==copied.rdstate());
            assert(direct.tellg()==copied.tellg());
            assert(source==before);
            ++comparisons;
        }
        direct.clear();direct.seekg(0,std::ios::end);
        assert(direct.tellg()==std::streampos(length));
        assert(direct.peek()==std::char_traits<char>::eof());
        direct.clear();
        direct.seekg(std::numeric_limits<std::streamoff>::min(),std::ios::cur);
        assert(direct.fail());
        direct.clear();
        direct.seekg(std::numeric_limits<std::streamoff>::max(),std::ios::cur);
        assert(direct.fail());
        direct.clear();direct.seekg(0);
        if(length){
            const int c=direct.get();
            direct.putback((char)(c^0xff));
            assert(direct.fail() && source==before);
        }
    }
    printf("%u stream comparisons passed\n",comparisons);
}
"""
class NestopiaStateInputTest(unittest.TestCase):
    def test_native(self):
        patches=PATCHES["nestopia"]
        _,old,new=next(p for p in patches if p[2].startswith("/* A synchronous LoadState"))
        self.assertTrue(new.endswith(old))
        helper=new[:-len(old)]
        for path,anchor,_ in patches:
            if anchor.startswith(("size_t retro_serialize_size(void)\n{",
                                  "bool retro_serialize(void *data, size_t size)\n{",
                                  "bool retro_unserialize(const void *data, size_t size)\n{")):
                self.assertTrue(remaining_compatibility_patch("nestopia",path,anchor))
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"state.cpp"
            path.write_text("#include <cassert>\n#include <cstdio>\n#include <cstring>\n"
                            "#include <sstream>\n#include <limits>\n"+helper+HARNESS)
            subprocess.run([cxx,"-std=c++98","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
