"""VICE crop classification: exact scalar/NEON comparison across all shared cores."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES


def helper():
    replacement = next(new for path, old, new in PATCHES["vice_x64sc"] if old == "#define CROP_DEBUG 0")
    return replacement.split("\n", 1)[1]


MODEL = r"""
#define AMBIENT_VICE_NEON 1
typedef struct {uint16_t v[8];} uint16x8_t;
typedef struct {uint16_t v[4];} uint16x4_t;
typedef struct {uint16x8_t val[2];} uint16x8x2_t;
typedef struct {uint64_t v;} uint64x1_t;
static uint16x8_t vdupq_n_u16(uint16_t x){uint16x8_t a;for(unsigned i=0;i<8;i++)a.v[i]=x;return a;}
static uint16x8_t vld1q_u16(const uint16_t *p){uint16x8_t a;for(unsigned i=0;i<8;i++)a.v[i]=p[i];return a;}
static uint16x8x2_t vld2q_u16(const uint16_t *p){uint16x8x2_t a;for(unsigned i=0;i<8;i++){a.val[0].v[i]=p[2*i];a.val[1].v[i]=p[2*i+1];}return a;}
static uint16x8_t vabdq_u16(uint16x8_t a,uint16x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=a.v[i]>b.v[i]?a.v[i]-b.v[i]:b.v[i]-a.v[i];return a;}
static uint16x8_t vcgtq_u16(uint16x8_t a,uint16x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=a.v[i]>b.v[i]?65535:0;return a;}
static uint16x4_t vget_low_u16(uint16x8_t a){uint16x4_t b;for(unsigned i=0;i<4;i++)b.v[i]=a.v[i];return b;}
static uint16x4_t vget_high_u16(uint16x8_t a){uint16x4_t b;for(unsigned i=0;i<4;i++)b.v[i]=a.v[i+4];return b;}
static uint16x4_t vorr_u16(uint16x4_t a,uint16x4_t b){for(unsigned i=0;i<4;i++)a.v[i]|=b.v[i];return a;}
static uint64x1_t vreinterpret_u64_u16(uint16x4_t a){uint64x1_t b={0};for(unsigned i=0;i<4;i++)b.v|=(uint64_t)a.v[i]<<(16*i);return b;}
static uint64_t vget_lane_u64(uint64x1_t a,int lane){(void)lane;return a.v;}
"""
SCENARIOS = r"""
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
static unsigned reference(const uint16_t *p,unsigned n,unsigned stride,uint16_t l,uint16_t r,unsigned diff,int top){
    unsigned found=0;
    if(!n)return 0;
    unsigned base=p[0];
    for(unsigned i=0;i<n;i++){
        unsigned pixel=p[i*stride];
        if((unsigned)abs((int)pixel-(int)base)>diff)found++;
        if((found && l==r && l!=pixel && r!=pixel) || (top && l!=base && r!=base))return 2|(found!=0);
    }
    return found!=0;
}
static uint32_t seed=1;
static uint16_t rnd(void){seed=seed*1664525u+1013904223u;return (uint16_t)(seed>>16);}
int main(void){
    unsigned cases=0;
    const unsigned thresholds[]={0,1,3000,6000,32767,65534,65535,65536};
    for(unsigned stride=1;stride<=2;stride++)for(unsigned n=0;n<=257;n++)for(unsigned off=0;off<8;off++){
        uint16_t *buf=malloc((off+stride*n+1)*sizeof(*buf));assert(buf);
        uint16_t *p=buf+off;
        for(unsigned mode=0;mode<8;mode++){
            uint16_t base=rnd(),border=rnd();
            for(unsigned i=0;i<stride*n;i++)p[i]=rnd();
            for(unsigned i=0;i<n;i++){
                if(mode==0||mode==1)p[i*stride]=base;
                else if(mode==2)p[i*stride]=i<8?base:border;
                else if(mode==3)p[i*stride]=i==n/2?border:base;
                else if(mode==4)p[i*stride]=i<8?base:(i==n-1?base:border);
            }
            for(unsigned t=0;t<sizeof(thresholds)/sizeof(thresholds[0]);t++)for(int top=0;top<2;top++){
                uint16_t l=mode==0||mode==5?base:border,r=mode==1||mode==6?rnd():l;
                unsigned expected=reference(p,n,stride,l,r,thresholds[t],top);
                assert(ambient_vice_crop_row(p,n,stride,l,r,thresholds[t],top)==expected);cases++;
            }
        }
        free(buf);
    }
    printf("%u row classifications passed\n",cases);
#ifdef AMBIENT_BENCHMARK
    static uint16_t rows[64][768];
    for(unsigned r=0;r<64;r++){uint16_t c=rnd();for(unsigned x=0;x<768;x++)rows[r][x]=c; if(r%8==0)rows[r][368]=c^0x8000;}
    volatile unsigned sink=0;
    for(int round=0;round<5;round++){
        double elapsed[2];
        for(int pass=0;pass<2;pass++){
            int candidate=pass^(round&1);clock_t start=clock();
            for(unsigned i=0;i<500000;i++){
                unsigned r=i&63;uint16_t *p=rows[r];
                sink+=candidate?ambient_vice_crop_row(p,384,2,p[0],p[0],6000,0):reference(p,384,2,p[0],p[0],6000,0);
            }
            elapsed[candidate]=(double)(clock()-start)/CLOCKS_PER_SEC;
        }
        printf("%.3fx (%.3fs -> %.3fs)\n",elapsed[0]/elapsed[1],elapsed[0],elapsed[1]);
    }
    printf("%u\n",sink);
#endif
}
"""
PREAMBLE="#include <stdint.h>\n"


class ViceCropTest(unittest.TestCase):
    def test_registry_and_incremental_scope(self):
        import ast
        from core_hotpath_patches import patched_sources
        from core_release_incremental import hotpath_fingerprint
        cores = ("vice_x64sc", "vice_x64", "vice_xscpu64", "vice_x128", "vice_xvic",
                 "vice_xplus4", "vice_xpet", "vice_xcbm2", "vice_xcbm5x0")
        scripts = Path(__file__).resolve().parent
        source = (scripts / "core_hotpath_remaining.py").read_text()
        nodes = []
        for node in ast.parse(source).body:
            if not isinstance(node, ast.AugAssign) or not isinstance(node.target, ast.Subscript):
                continue
            target = node.target
            if not isinstance(target.value, ast.Name) or target.value.id != "PATCHES":
                continue
            if not isinstance(target.slice, ast.Constant) or target.slice.value not in cores:
                continue
            if not isinstance(node.value, ast.List):
                continue
            patches = ast.literal_eval(node.value)
            if patches and patches[0][0:2] == ["retrodep/video.c", "#define CROP_DEBUG 0"]:
                nodes.append((target.slice.value, node, patches))
        self.assertCountEqual([core for core, _, _ in nodes], cores)
        for core, _, patches in nodes:
            self.assertEqual(patches, nodes[0][2])
            self.assertEqual(PATCHES[core][-len(patches):], patches)
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("retrodep/video.c", patched_sources(core, "arm64-v8a", profile))
        removed = {line for _, node, _ in nodes for line in range(node.lineno, node.end_lineno + 1)}
        before = "".join(line for i, line in enumerate(source.splitlines(keepends=True), 1) if i not in removed)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "scripts").mkdir()
            shutil.copyfile(scripts / "core_hotpath_patches.py", root / "scripts/core_hotpath_patches.py")
            (root / "scripts/core_hotpath_remaining.py").write_text(before)
            for core in cores:
                self.assertNotEqual(hotpath_fingerprint(core, root), hotpath_fingerprint(core, scripts.parent))
            for core in ("gambatte", "handy", "mesen", "mednafen_vb"):
                self.assertEqual(hotpath_fingerprint(core, root), hotpath_fingerprint(core, scripts.parent))

    def test_native(self):
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        native=platform.machine().lower() in {"aarch64","arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"crop.c"
            for vector in (False,True):
                body=helper()
                if not vector or not native:
                    body=body.replace("#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)","#if 0")
                path.write_text(PREAMBLE+(MODEL if vector and not native else "")+body+SCENARIOS)
                binary=path.with_suffix("")
                subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror","-fsanitize=undefined","-fno-sanitize-recover=all",str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True,timeout=30)

    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"crop.c"
            path.write_text(PREAMBLE+helper()+r"""
unsigned crop(const uint16_t *p,unsigned n,unsigned stride,uint16_t l,uint16_t r,unsigned diff,int top){return ambient_vice_crop_row(p,n,stride,l,r,diff,top);}
""")
            for target,flags,expected in (("aarch64-none-elf",[],("uabd","ld2")),("armv7a-none-eabi",["-mfpu=neon", "-mfloat-abi=softfp"],("vabd.u16","vld2.16"))):
                asm=path.with_suffix(".s")
                subprocess.run([clang,"--target="+target,*flags,"-ffreestanding","-std=c99","-O2","-S",str(path),"-o",str(asm)],check=True)
                for token in expected:
                    self.assertIn(token,asm.read_text())


if __name__ == "__main__":
    unittest.main()
