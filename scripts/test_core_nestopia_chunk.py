"""Nestopia nested chunk arithmetic must not overflow or read a short header."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <cassert>
#include <stdint.h>
#include <cstdio>
#include <vector>
typedef uint32_t dword;
enum Result { RESULT_ERR_CORRUPT_FILE };
struct Chunks {
    std::vector<dword> values;
    size_t Size() const { return values.size(); }
    dword& Back(){return values.back();}
    void Append(dword n){values.push_back(n);}
};
struct Stream {
    dword length;
    unsigned reads,peeks;
    Stream(dword n):length(n),reads(0),peeks(0){}
    dword Read32(){return reads++==0?0x12345678u:length;}
    dword Peek32(){++peeks;return 0x12345678u;}
};
struct Loader {
    Chunks chunks;Stream stream;
    Loader(dword n):stream(n){}
    dword Begin();dword Check();
};
"""
HARNESS = r"""static void check(dword parent,dword child){
    Loader l(child);l.chunks.Append(parent);
    bool error=false;dword value=0;
    try{value=l.Check();}catch(Result r){assert(r==RESULT_ERR_CORRUPT_FILE);error=true;}
    assert(error==(parent>0&&parent<8));
    assert(l.stream.peeks==unsigned(parent>=8));
    assert(l.stream.reads==0);
    if(parent>=8)assert(value==0x12345678u);
    error=false;value=0;
    try{value=l.Begin();}catch(Result r){assert(r==RESULT_ERR_CORRUPT_FILE);error=true;}
    const bool valid=parent>=8&&child<=parent-8;
    assert(error==(parent!=0&&!valid));
    assert(l.stream.reads==(parent>=8?2u:0u));
    if(valid){assert(value==0x12345678u&&l.chunks.Size()==2);assert(l.chunks.values[0]==parent-8-child&&l.chunks.Back()==child);}
    else{assert(l.chunks.Size()==1&&l.chunks.Back()==parent);}
}
int main(){
    unsigned count=0;
    for(dword p=0;p<256;p++)for(dword c=0;c<256;c++){check(p,c);++count;}
    const dword edges[]={0,1,7,8,9,0x7ffffff7u,0x7fffffffu,0x80000000u,0xfffffff7u,0xfffffff8u,0xfffffffeu,0xffffffffu};
    for(unsigned p=0;p<sizeof(edges)/sizeof(edges[0]);p++)for(unsigned c=0;c<sizeof(edges)/sizeof(edges[0]);c++){check(edges[p],edges[c]);++count;}
    for(unsigned i=0;i<sizeof(edges)/sizeof(edges[0]);i++){Loader l(edges[i]);assert(l.Check()==0x12345678u);assert(l.Begin()==0x12345678u&&l.chunks.Size()==1&&l.chunks.Back()==edges[i]);++count;}
    printf("%u chunk parser cases passed\n",count);
}"""

class NestopiaChunkTest(unittest.TestCase):
    def test_native(self):
        patches = [p for p in PATCHES["nestopia"] if p[0] == "source/core/NstState.cpp"]
        self.assertEqual(len(patches), 2)
        for path, old, new in patches:
            self.assertTrue(remaining_compatibility_patch("nestopia",path,old))
        helpers="\n\n".join("\n".join(line[3:] if line.startswith("\t\t\t") else line
                                  for line in new.split("\n")) for _,_,new in patches)
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"chunk.cpp"
            path.write_text(PREAMBLE+helpers+"\n"+HARNESS)
            subprocess.run([cxx,"-std=c++98","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
