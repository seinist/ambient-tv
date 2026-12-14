"""Vectrex VBO upload/binding/fallback contract (mocked GL calls)."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HEADER = r"""#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
typedef int GLint, GLsizei;
typedef unsigned GLuint, GLenum;
typedef ptrdiff_t GLsizeiptr;
typedef unsigned char GLboolean;
#define GL_ARRAY_BUFFER 0x8892
#define GL_ARRAY_BUFFER_BINDING 0x8894
#define GL_STREAM_DRAW 0x88e0
#define GL_NO_ERROR 0
#define GL_UNSIGNED_SHORT 0x1403
#define GL_BYTE 0x1400
#define GL_UNSIGNED_BYTE 0x1401
#define GL_FALSE 0
typedef struct {uint32_t pos; union {uint32_t rest; struct {uint16_t offsets; int8_t colour; uint8_t packedTexCoords;};};} GLVERTEX;
static GLVERTEX vertices[18*8];
static GLuint vbo, positionAttribLocation=0, offsetAttribLocation=1, colourAttribLocation=2, packedTexCoordsAttribLocation=3;
"""
MOCK = r"""static GLuint bound, attr_buffer[4], created;
static uintptr_t attr_pointer[4];
static unsigned enabled, uploads, binds, queries, error, gen_fail, bind_fail, upload_fail;
static GLsizeiptr uploaded_size;
static GLVERTEX uploaded_data[18*8];
static void glGetIntegerv(GLenum name, GLint *p){assert(name==GL_ARRAY_BUFFER_BINDING);++queries;*p=(GLint)bound;}
static void glGenBuffers(GLsizei n,GLuint *id){assert(n==1);*id=gen_fail?0:++created+100;}
static void glBindBuffer(GLenum target,GLuint id){assert(target==GL_ARRAY_BUFFER);++binds;if(bind_fail&&id==vbo&&id){error=0x502;return;}bound=id;}
static void glBufferData(GLenum target,GLsizeiptr size,const void *p,GLenum mode){assert(target==GL_ARRAY_BUFFER&&bound==vbo&&mode==GL_STREAM_DRAW&&size>=0&&(size_t)size<=sizeof(uploaded_data));uploaded_size=size;memcpy(uploaded_data,p,(size_t)size);++uploads;if(upload_fail)error=0x505;}
static GLenum glGetError(void){unsigned e=error;error=0;return e;}
static void glVertexAttribPointer(GLuint i,GLint size,GLenum type,GLboolean normal,GLsizei stride,const void *p){
 assert(i<4 && stride==sizeof(GLVERTEX)&&!normal);assert(size==(i<2?2:1));assert(type==(i==0?GL_UNSIGNED_SHORT:i==3?GL_UNSIGNED_BYTE:GL_BYTE));attr_buffer[i]=bound;attr_pointer[i]=(uintptr_t)p;
}
static void glEnableVertexAttribArray(GLuint i){assert(i<4);enabled|=1u<<i;}
static void glDisableVertexAttribArray(GLuint i){assert(i<4);enabled&=~(1u<<i);}
"""
CASES = r"""int main(void){
 const size_t offsets[]={offsetof(GLVERTEX,pos),offsetof(GLVERTEX,offsets),offsetof(GLVERTEX,colour),offsetof(GLVERTEX,packedTexCoords)};
 unsigned checks=0;
 for(unsigned round=0;round<1024;++round){
   GLint previous=-1;unsigned old=round+2000;bound=old;enabled=0;uploads=binds=queries=0;
   vbo=round&1?77:0;gen_fail=bind_fail=upload_fail=0;error=0;
   for(size_t i=0;i<sizeof(vertices)/sizeof(vertices[0]);i++){vertices[i].pos=(uint32_t)i*round;vertices[i].rest=~vertices[i].pos;}
   assert(!ambient_vecx_begin_vertices(0,&previous)&&!ambient_vecx_begin_vertices(-1,&previous)&&!ambient_vecx_begin_vertices(145,&previous));
   assert(bound==old&&previous==-1&&!enabled&&!queries&&!binds&&!uploads);
   GLint count=(GLint)(1+round%144);
   assert(ambient_vecx_begin_vertices(count,&previous));
   assert(previous==(GLint)old&&bound==vbo&&enabled==15&&uploads==1&&uploaded_size==(GLsizeiptr)((size_t)count*sizeof(GLVERTEX)));
   assert(!memcmp(vertices,uploaded_data,(size_t)uploaded_size));
   for(unsigned i=0;i<4;i++){assert(attr_buffer[i]==vbo&&attr_pointer[i]==offsets[i]);++checks;}
   ambient_vecx_end_vertices(previous);assert(bound==old&&!enabled);
   /* Allocation and upload failures must not use a stale VBO's data. */
   for(unsigned failure=0;failure<3;++failure){
      vbo=failure?77:0;gen_fail=!failure;upload_fail=failure==1;bind_fail=failure==2;error=0;bound=old;previous=-1;uploads=0;
#ifdef CORE
      assert(!ambient_vecx_begin_vertices(count,&previous));assert(bound==old&&!enabled);
#else
      assert(ambient_vecx_begin_vertices(count,&previous));assert(bound==0&&enabled==15);
      for(unsigned i=0;i<4;i++){assert(attr_buffer[i]==0&&attr_pointer[i]==(uintptr_t)vertices+offsets[i]);++checks;}
      ambient_vecx_end_vertices(previous);assert(bound==old&&!enabled);
#endif
      assert(uploads==(failure==1));
   }
 }
 printf("1024 success cases, 3072 failure cases, %u attribute checks\n",checks);return 0;
}
"""


class VecxVboTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        path, old, new = next(p for p in PATCHES["vecx"]
                              if p[1].startswith("static void context_destroy(void)"))
        self.assertTrue(remaining_compatibility_patch("vecx", path, old))
        kernel = new.split("static void context_destroy(void)", 1)[0].rstrip() + "\n"
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "vbo.c"
            path.write_text(HEADER + MOCK + kernel + CASES)
            for flags in ([], ["-DCORE"]):
                binary = path.with_suffix("")
                subprocess.run([compiler, "-std=gnu99", "-O2", *flags, "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                                "-no-pie", str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
