"""Validate bounded Nestopia mono PCM sample parsing against the pinned patch."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <vector>
struct RFILE {
   const unsigned char *data;
   size_t available, offset, step;
   int64_t reported;
   int error;
};
static int64_t filestream_get_size(RFILE *f){return f->reported;}
static int64_t filestream_read(RFILE *f,void *dst,size_t n)
{
   if(f->offset==f->available)
      return f->error==1 ? -1 : f->error==2 ? INT64_MAX : 0;
   size_t count=f->available-f->offset;
   if(count>n)count=n;
   if(count>f->step)count=f->step;
   memcpy(dst,f->data+f->offset,count);
   f->offset+=count;
   return count;
}
"""
HARNESS = r"""typedef std::vector<unsigned char> Bytes;
static void u16(Bytes &v, unsigned n){v.push_back(n&255);v.push_back((n>>8)&255);}
static void u32(Bytes &v, uint32_t n){for(unsigned i=0;i<4;i++)v.push_back((n>>(8*i))&255);}
static void set32(Bytes &v,size_t p,uint32_t n){for(unsigned i=0;i<4;i++)v[p+i]=(n>>(8*i))&255;}
static void tag(Bytes &v,const char *s){v.insert(v.end(),s,s+4);}
static void chunk(Bytes &v,const char *s,const Bytes &payload,bool pad=true){tag(v,s);u32(v,payload.size());v.insert(v.end(),payload.begin(),payload.end());if(pad && payload.size()%2)v.push_back(0);}
static Bytes fmt(unsigned bits,unsigned rate,unsigned channels){Bytes f;u16(f,1);u16(f,channels);u32(f,rate);u32(f,rate*channels*bits/8);u16(f,channels*bits/8);u16(f,bits);return f;}
static Bytes riff(){Bytes v;tag(v,"RIFF");u32(v,0);tag(v,"WAVE");return v;}
static void finish(Bytes &v){set32(v,4,v.size()-8);}
static bool parse(const Bytes &v,AmbientNestopiaWav &out){return ambient_nestopia_wav(v.empty()?NULL:&v[0],v.size(),out);}
int main(){unsigned cases=0;AmbientNestopiaWav out;
 const unsigned rates[]={8000,11025,22050,44100,48000,96000};
 for(unsigned bits=8;bits<=16;bits+=8)for(unsigned r=0;r<6;r++)for(unsigned frames=1;frames<=128;frames++)for(unsigned layout=0;layout<8;layout++){
   Bytes v=riff(),pcm(frames*bits/8,0xa5),junk(3,0x33),f=fmt(bits,rates[r],1);
   if(layout&1)chunk(v,"JUNK",junk);
   if(layout&2){chunk(v,"data",pcm);chunk(v,"fmt ",f);}else{chunk(v,"fmt ",f);chunk(v,"data",pcm,!(layout&4));}
   finish(v);assert(parse(v,out));assert(out.frames==frames&&out.bits==bits&&out.rate==rates[r]);assert(!memcmp(out.data,&pcm[0],pcm.size()));++cases;
   for(size_t n=0;n<v.size();n++){assert(!ambient_nestopia_wav(&v[0],n,out));++cases;}
 }
 Bytes v=riff();chunk(v,"fmt ",fmt(16,44100,1));chunk(v,"data",Bytes(12,1));finish(v);
 for(unsigned k=0;k<8;k++){Bytes x=v;const unsigned offsets[]={4,16,20,22,24,28,32,40};set32(x,offsets[k],0xffffffffu);assert(!parse(x,out));++cases;}
 for(unsigned c=0;c<4;c++){if(c==1)continue;Bytes x=riff();chunk(x,"fmt ",fmt(16,44100,c));chunk(x,"data",Bytes(12,1));finish(x);assert(!parse(x,out));++cases;}
 for(unsigned n=0;n<3;n++){Bytes x=riff();chunk(x,"fmt ",fmt(16,44100,1));if(n==0)chunk(x,"fmt ",fmt(16,44100,1));if(n==1)chunk(x,"data",Bytes(1,1));else if(n==0)chunk(x,"data",Bytes(12,1));finish(x);assert(!parse(x,out));++cases;}
 Bytes extra=v;extra.insert(extra.end(),100,0x77);assert(parse(extra,out)&&out.frames==6);++cases;
 for(size_t step=1;step<=extra.size();++step){
   RFILE f={&extra[0],extra.size(),0,step,INT64_MAX,0};size_t len=99;
   unsigned char *data=ambient_nestopia_read_wav(&f,len);
   assert(data && len==v.size() && f.offset==v.size() && !memcmp(data,&v[0],len));
   free(data);++cases;
 }
 for(size_t n=0;n<v.size();++n)for(int mode=0;mode<3;++mode){
   RFILE f={&v[0],n,0,3,static_cast<int64_t>(v.size()),mode};size_t len=99;
   assert(!ambient_nestopia_read_wav(&f,len)&&!len);++cases;
 }
 for(size_t n=0;n<v.size();++n){
   RFILE f={&v[0],v.size(),0,3,static_cast<int64_t>(n),0};size_t len=99;
   assert(!ambient_nestopia_read_wav(&f,len)&&!len&&f.offset<=12);++cases;
 }
 const uint32_t bad_sizes[]={0,3,32u*1024u*1024u-7u,0xffffffffu};
 for(unsigned k=0;k<sizeof(bad_sizes)/sizeof(bad_sizes[0]);++k){
   Bytes x=v;set32(x,4,bad_sizes[k]);RFILE f={&x[0],x.size(),0,2,INT64_MAX,0};size_t len=99;
   assert(!ambient_nestopia_read_wav(&f,len)&&!len&&f.offset==12);++cases;
 }
 for(unsigned i=0;i<2;++i){
   Bytes x=v;x[i?8:0]='X';RFILE f={&x[0],x.size(),0,4,INT64_MAX,0};size_t len=99;
   assert(!ambient_nestopia_read_wav(&f,len)&&!len&&f.offset==12);++cases;
 }
 printf("%u WAV parser checks passed\n",cases);
}
"""

class NestopiaWavTest(unittest.TestCase):
    def test_native(self):
        path, old, new = next(p for p in PATCHES["nestopia"]
                              if p[1].startswith("static void load_wav("))
        self.assertTrue(remaining_compatibility_patch("nestopia",path,old))
        helper = new[:new.index("\nstatic void load_wav(")]
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"wav.cpp"
            path.write_text(PREAMBLE+helper+"\n"+HARNESS)
            subprocess.run([cxx,"-std=c++98","-O1","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            "-no-pie",str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
