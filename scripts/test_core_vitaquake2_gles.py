"""The OpenGL ES backend of vitaQuake II's renderer, run against a recording OpenGL ES mock."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

import core_vulkan_frame_contract as contract
from core_acceleration_audit import requirements
from core_hotpath_patches import patched_sources

CANDIDATES = Path(__file__).parent / "native_core_candidates"
CORES = ("vitaquake2", "vitaquake2_rogue", "vitaquake2_xatrix", "vitaquake2_zaero")

LIBRETRO = r'''#pragma once
#include <stdbool.h>
#include <stdint.h>
enum retro_log_level { RETRO_LOG_DEBUG, RETRO_LOG_INFO, RETRO_LOG_WARN, RETRO_LOG_ERROR };
typedef void (*retro_log_printf_t)(enum retro_log_level, const char *, ...);
enum { RETRO_HW_CONTEXT_OPENGLES2 = 2 };
struct retro_hw_render_callback { int context_type; bool depth, stencil, bottom_left_origin; };
'''

GL_NAMES = """BLEND CULL_FACE DEPTH_TEST SCISSOR_TEST STENCIL_TEST TEXTURE_2D TRIANGLES TRIANGLE_FAN TRIANGLE_STRIP
LINE_STRIP RGBA RGB LUMINANCE UNSIGNED_BYTE UNSIGNED_SHORT FLOAT FALSE TRUE NEAREST_MIPMAP_LINEAR LINEAR REPEAT
TEXTURE_MIN_FILTER TEXTURE_MAG_FILTER TEXTURE_WRAP_S TEXTURE_WRAP_T REPLACE FRAMEBUFFER COLOR_BUFFER_BIT TEXTURE0
VERTEX_SHADER FRAGMENT_SHADER COMPILE_STATUS LINK_STATUS UNPACK_ALIGNMENT RENDERER VERSION ARRAY_BUFFER
ELEMENT_ARRAY_BUFFER LESS BACK ONE ZERO ALWAYS KEEP SRC_COLOR""".split()

# Every entry point the backend may call that the assertions do not look at.
IGNORED = """glDepthMask(int a) glCullFace(int a) glDepthFunc(int a) glStencilFunc(int a,int b,unsigned c)
glStencilOp(int a,int b,int c) glViewport(int a,int b,int c,int d) glScissor(int a,int b,int c,int d)
glDepthRangef(float a,float b) glClearColor(float a,float b,float c,float d) glClearStencil(int a) glClear(int a)
glBindFramebuffer(int a,unsigned b) glReadPixels(int a,int b,int c,int d,int e,int f,void*g) glUniform1f(int a,float b)
glUniform1i(int a,int b) glShaderSource(unsigned a,int b,const char*const*c,const int*d) glCompileShader(unsigned a)
glGetShaderInfoLog(unsigned a,int b,int*c,char*d) glDeleteShader(unsigned a) glAttachShader(unsigned a,unsigned b)
glBindAttribLocation(unsigned a,unsigned b,const char*c) glLinkProgram(unsigned a) glDeleteProgram(unsigned a)
glPixelStorei(int a,int b) glActiveTexture(int a) glBindBuffer(int a,unsigned b) glEnableVertexAttribArray(unsigned a)
glColorMask(int a,int b,int c,int d) glGenerateMipmap(int a) glTexParameteri(int a,int b,int c)
glDrawArrays(int a,int b,int c)"""

HARNESS = r'''#include <assert.h>
#include <stdio.h>
#include "ambient_gles.c"
static int draws, last_count, blend_on, bound, uploads, created;
static float last_matrix[16];
static uint16_t last_indices[64];
static uint32_t uploaded[16];
static const vertex_t *client;
static int deleted;
void glEnable(int c) { if (c == GL_BLEND) blend_on = 1; }
void glDisable(int c) { if (c == GL_BLEND) blend_on = 0; }
void glBlendFunc(int a, int b) { }
void glGenTextures(int n, unsigned *names) { *names = ++created; }
void glDeleteTextures(int n, const unsigned *names) { deleted++; }
void glBindTexture(int k, unsigned name) { bound = (int)name; }
void glTexImage2D(int k, int l, int i, int w, int h, int b, int f, int t, const void *p)
{ assert(i == GL_RGBA && f == GL_RGBA); uploads++; if (p) memcpy(uploaded, p, 4 * (w * h < 16 ? w * h : 16)); }
void glTexSubImage2D(int k, int l, int x, int y, int w, int h, int f, int t, const void *p) { memcpy(uploaded, p, 4 * w * h); }
void glVertexAttribPointer(unsigned i, int s, int t, int n, int stride, const void *p) { if (!i) client = (const vertex_t*)p; }
void glDrawElements(int mode, int count, int type, const void *p)
{ assert(mode == GL_TRIANGLES); draws++; last_count = count; memcpy(last_indices, p, 2 * (count < 64 ? count : 64)); }
void glUseProgram(unsigned p) { }
void glUniformMatrix4fv(int l, int n, int t, const float *m) { memcpy(last_matrix, m, sizeof(last_matrix)); }
unsigned glCreateShader(int k) { return 1; }
unsigned glCreateProgram(void) { return 1; }
void glGetShaderiv(unsigned s, int n, int *v) { *v = 1; }
void glGetProgramiv(unsigned s, int n, int *v) { *v = 1; }
int glGetUniformLocation(unsigned p, const char *n) { return 0; }
const unsigned char *glGetString(int n) { return (const unsigned char*)"mock"; }

static float quad[12] = { 0,0,0, 1,0,0, 1,1,0, 0,1,0 };
static float uv[8] = { 0,0, 1,0, 1,1, 0,1 };
static int near_to(float a, float b) { return fabsf(a - b) < 1e-5f; }

int main(void)
{
   struct retro_hw_render_callback hw = { 0 };
   uint32_t pixels[4] = { 0x10203040u, 0x00ffffffu, 0xff000001u, 0x7f010203u };
   float colors_in[16] = { 2,-1,.5f,1, 1,1,1,1, 0,0,0,0, 1,1,1,.5f }, m[16];
   int i, before;
   ambient_gles_configure(&hw, NULL);
   assert(hw.context_type == RETRO_HW_CONTEXT_OPENGLES2 && hw.depth && hw.stencil && hw.bottom_left_origin);
   assert(ambient_gles_context_reset());
   ambient_gles_begin_frame(7);
   qglEnableClientState(GL_VERTEX_ARRAY);
   qglEnableClientState(GL_TEXTURE_COORD_ARRAY);
   qglVertexPointer(3, GL_FLOAT, 0, quad);
   qglTexCoordPointer(2, GL_FLOAT, 0, uv);

   /* RGB textures lose their stored alpha, RGBA textures keep it. */
   qglBindTexture(GL_TEXTURE_2D, 1153);
   qglTexImage2D(GL_TEXTURE_2D, 0, 3, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
   assert(uploaded[0] == 0xff203040u && uploaded[1] == 0xffffffffu);
   qglBindTexture(GL_TEXTURE_2D, 1154);
   qglTexImage2D(GL_TEXTURE_2D, 0, 4, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
   assert(!memcmp(uploaded, pixels, sizeof(pixels)));
   qglTexImage2D(GL_TEXTURE_2D, 0, GL_INTENSITY, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
   assert(uploaded[0] == 0x40404040u);

   /* Polygons with equal state become one draw, in order; toggling back and forth costs nothing. */
   qglBindTexture(GL_TEXTURE_2D, 1153);
   ambient_gles_draw(GL_TRIANGLE_FAN, 4);
   qglEnable(GL_BLEND); qglDisable(GL_BLEND);
   qglBindTexture(GL_TEXTURE_2D, 1154); qglBindTexture(GL_TEXTURE_2D, 1153);
   ambient_gles_draw(GL_TRIANGLE_STRIP, 4);
   assert(draws == 0);
   qglEnable(GL_BLEND);
   ambient_gles_draw(GL_TRIANGLES, 3);
   assert(draws == 1 && last_count == 12 && !blend_on);
   { static const uint16_t expected[12] = { 0,1,2, 0,2,3, 4,5,6, 6,5,7 }; assert(!memcmp(last_indices, expected, sizeof(expected))); }
   qglDisable(GL_BLEND);
   ambient_gles_end_frame();
   assert(draws == 2 && last_count == 3);

   /* GL_REPLACE: white; an RGB texture keeps the primary alpha, an RGBA texture ignores it. */
   ambient_gles_begin_frame(7);
   qglTexEnvi(0, GL_TEXTURE_ENV_MODE, GL_REPLACE);
   qglColor4f(.2f, .2f, .2f, .5f);
   ambient_gles_draw(GL_TRIANGLES, 3);
   assert(client[0].color[0] == 255 && client[0].color[3] == 128);
   qglBindTexture(GL_TEXTURE_2D, 1154);
   qglTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
   ambient_gles_draw(GL_TRIANGLES, 3);
   assert(client[0].color[3] == 255);
   /* GL_MODULATE: clamped vertex colours. */
   qglTexEnvi(0, GL_TEXTURE_ENV_MODE, GL_MODULATE);
   qglEnableClientState(GL_COLOR_ARRAY);
   qglColorPointer(4, GL_FLOAT, 0, colors_in);
   ambient_gles_draw(GL_TRIANGLE_FAN, 4);
   assert(client[3].color[0] == 255 && client[3].color[1] == 0 && client[3].color[2] == 128 && client[6].color[3] == 128);
   qglDisableClientState(GL_COLOR_ARRAY);

   /* Matrices as in OpenGL: the last call is applied to the vertices first. */
   qglMatrixMode(GL_PROJECTION); qglLoadIdentity(); qglOrtho(0, 640, 480, 0, -1, 1);
   qglMatrixMode(GL_MODELVIEW); qglLoadIdentity(); qglTranslatef(10, 20, 0);
   qglPushMatrix(); qglRotatef(90, 0, 0, 1); qglScalef(2, 2, 1);
   qglGetFloatv(GL_MODELVIEW_MATRIX, m);
   assert(near_to(m[0], 0) && near_to(m[1], 2) && near_to(m[4], -2) && near_to(m[12], 10) && near_to(m[13], 20));
   qglPopMatrix();
   qglGetFloatv(GL_MODELVIEW_MATRIX, m);
   assert(near_to(m[0], 1) && near_to(m[12], 10));
   ambient_gles_draw(GL_TRIANGLES, 3);
   ambient_gles_end_frame();
   assert(near_to(last_matrix[0], 2 / 640.f) && near_to(last_matrix[12], 20 / 640.f - 1) && near_to(last_matrix[13], 1 - 40 / 480.f));
   for (i = 0; i < 100; i++) qglPushMatrix();
   for (i = 0; i < 200; i++) qglPopMatrix();

   /* A batch never exceeds 16-bit indices, and degenerate draws leave nothing behind. */
   ambient_gles_begin_frame(7);
   before = draws;
   ambient_gles_draw(GL_TRIANGLE_FAN, 2);
   ambient_gles_end_frame();
   assert(draws == before);
   ambient_gles_begin_frame(7);
   for (i = 0; i < 20000; i++) ambient_gles_draw(GL_TRIANGLE_FAN, 4);
   ambient_gles_end_frame();
   assert(draws == before + 2);

   /* A lost context: the lightmap returns with its partial update; rejected updates change nothing. */
   qglBindTexture(GL_TEXTURE_2D, 1025);
   qglTexImage2D(GL_TEXTURE_2D, 0, 3, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
   { uint32_t patch = 0x00aabbccu; qglTexSubImage2D(GL_TEXTURE_2D, 0, 1, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, &patch);
     qglTexSubImage2D(GL_TEXTURE_2D, 0, 2, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, &patch); }
   ambient_gles_context_destroy();
   assert(deleted == 3);
   ambient_gles_draw(GL_TRIANGLES, 3);
   qglTexImage2D(GL_TEXTURE_2D, 0, 3, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, textures[1025].copy);
   memset(uploaded, 0, sizeof(uploaded));
   before = uploads;
   assert(ambient_gles_context_reset());
   assert(uploads == before + 1 && uploaded[0] == 0xff203040u && uploaded[3] == 0xffaabbccu);
   { GLuint name = 1025; qglDeleteTextures(1, &name); }
   assert(!textures[1025].copy);
   qglBindTexture(GL_TEXTURE_2D, 999999);
   assert(wanted.texture == 1025);
   ambient_gles_release();
   ambient_gles_draw(GL_TRIANGLES, 3);
   puts("ok");
   return 0;
}
'''


class Vitaquake2GlesTest(unittest.TestCase):
    def test_backend(self):
        compiler = shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")
        if not compiler:
            self.skipTest("No C compiler")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "GLES2").mkdir()
            shutil.copyfile(CANDIDATES / "vitaquake2_gles.c", root / "ambient_gles.c")
            shutil.copyfile(CANDIDATES / "vitaquake2_gles.h", root / "ambient_gles.h")
            values = "\n".join(f"#define GL_{name} {0 if name in ('FALSE', 'ZERO') else 1 if name in ('TRUE', 'ONE') else 0x9000 + i}"
                               for i, name in enumerate(GL_NAMES))
            ignored = "\n".join(f"static void {call} {{ }}" for call in re.findall(r"gl\w+\([^)]*\)", IGNORED))
            called = """void glEnable(int);void glDisable(int);void glBlendFunc(int,int);void glGenTextures(int,unsigned*);
void glDeleteTextures(int,const unsigned*);void glBindTexture(int,unsigned);
void glTexImage2D(int,int,int,int,int,int,int,int,const void*);void glTexSubImage2D(int,int,int,int,int,int,int,int,const void*);
void glVertexAttribPointer(unsigned,int,int,int,int,const void*);void glDrawElements(int,int,int,const void*);void glUseProgram(unsigned);
void glUniformMatrix4fv(int,int,int,const float*);unsigned glCreateShader(int);unsigned glCreateProgram(void);
void glGetShaderiv(unsigned,int,int*);void glGetProgramiv(unsigned,int,int*);int glGetUniformLocation(unsigned,const char*);
const unsigned char*glGetString(int);"""
            types = ("typedef unsigned GLenum,GLuint,GLbitfield;typedef int GLint,GLsizei;typedef float GLfloat,GLclampf;"
                     "typedef void GLvoid;typedef unsigned char GLboolean;")
            (root / "GLES2/gl2.h").write_text(f"#pragma once\n{values}\n{types}\n{called}\n{ignored}\n")
            (root / "libretro.h").write_text(LIBRETRO)
            source = (CANDIDATES / "vitaquake2_gles.c").read_text()
            # The entry points exactly as the core declares them, without the engine headers.
            pointers = sorted(set(re.findall(r"qgl(\w+) = es_\1;", source)))
            self.assertEqual(len(pointers), 43)
            signatures = {name: re.search(rf"static void es_{name}\(([^)]*)\)", source).group(1) for name in pointers}
            (root / "gl_local.h").write_text(
                "#pragma once\n#include \"ambient_gles.h\"\n#define TEXNUM_LIGHTMAPS 1024\n#define TEXNUM_IMAGES 1153\n"
                "#define MAX_GLTEXTURES 1024\n#ifndef M_PI\n#define M_PI 3.14159265358979323846\n#endif\n" +
                "".join(f"static void (*qgl{name})({args});\n" for name, args in signatures.items()))
            (root / "test.c").write_text(HARNESS)
            for flags in (("-O2",), ("-O1", "-fsanitize=address,undefined", "-fno-sanitize-recover=all")):
                build = subprocess.run([compiler, "-std=gnu11", "-Wall", "-Wno-unused", *flags, "-I", str(root),
                                        str(root / "test.c"), "-lm", "-o", str(root / "test")], capture_output=True, text=True, timeout=120)
                if build.returncode and flags[0] == "-O1":
                    continue  # No sanitizer runtime on this host.
                self.assertEqual(build.returncode, 0, build.stderr)
                self.assertNotIn("warning", build.stderr)
                run = subprocess.run([str(root / "test")], capture_output=True, text=True, timeout=60)
                self.assertEqual((run.returncode, run.stdout), (0, "ok\n"), run.stderr)

    @staticmethod
    def pinned_sources(root):
        """The anchors of the pinned source, enough for the recipe."""
        extra = ("#define GL_FUNCS_NUM 44\n\ntypedef struct api_entry{\n   void *ptr;\n} api_entry;\n\napi_entry funcs[GL_FUNCS_NUM];\n"
                 "static bool initialize_gl()\n{\n   funcs[0].ptr = hw_render.get_proc_address(\"glBlendFunc\");\n   return true;\n}\n")
        for relative, changes in contract.VITAQUAKE2_GLES_PATCHES.items():
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("\n".join(old for old, _ in changes) + (extra if relative.endswith("libretro.c") else ""))

    def test_recipe_replaces_the_desktop_loader(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.pinned_sources(root)
            contract.prepare_vitaquake2_gles(root)
            source = (root / "libretro/libretro.c").read_text()
            for gone in ("glsm", "glsym", "get_proc_address", "RETRO_HW_CONTEXT_OPENGL;", "funcs["):
                self.assertNotIn(gone, source)
            self.assertIn("strcasecmp(var.value, \"software\")", source)
            android = (root / "jni/Android.mk").read_text()
            self.assertIn("$(REFGL) $(CORE_DIR)/ref_gl/ambient_gles.c", android)
            self.assertIn("-lGLESv2", android)
            for suffix in "ch":
                self.assertEqual((root / f"ref_gl/ambient_gles.{suffix}").read_bytes(),
                                 (CANDIDATES / f"vitaquake2_gles.{suffix}").read_bytes())

    def test_drift_changes_nothing(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.pinned_sources(root)
            path = root / "jni/Android.mk"
            path.write_text(path.read_text().replace("LOCAL_C_INCLUDES", "OTHER"))
            before = {p: p.read_bytes() for p in root.rglob("*") if p.is_file()}
            with self.assertRaises(ValueError):
                contract.prepare_vitaquake2_gles(root)
            self.assertEqual(before, {p: p.read_bytes() for p in root.rglob("*") if p.is_file()})

    def test_every_quake2_core_is_covered(self):
        for core in CORES:
            for profile in ("baseline", "optimized", "optimized-a57"):
                with self.subTest(core=core, profile=profile):
                    self.assertIn("ref_gl/ambient_gles.c", patched_sources(core, "arm64-v8a", profile))
                    self.assertEqual(requirements(core, "arm64-v8a", profile)["gles_renderer"],
                                     ("ref_gl/ambient_gles.c", (("HAVE_OPENGL", "1"),)))

    def test_backend_source_is_part_of_the_fingerprint(self):
        import core_release_incremental as incremental
        job = {"core": "vitaquake2_rogue", "abi": "arm64-v8a", "profile": "optimized", "cflags": "-O3", "ldflags": ""}
        repository = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            shutil.copytree(repository / "scripts", root / "scripts", ignore=shutil.ignore_patterns("patches", "__pycache__"))
            (root / ".github/workflows").mkdir(parents=True)
            shutil.copyfile(repository / ".github/workflows/cores-build-shard.yml", root / ".github/workflows/cores-build-shard.yml")
            before = incremental.fingerprint(job, "ndk", root)
            other = incremental.fingerprint({**job, "core": "tyrquake"}, "ndk", root)
            backend = root / "scripts/native_core_candidates/vitaquake2_gles.c"
            backend.write_text(backend.read_text() + "\n")
            self.assertNotEqual(before, incremental.fingerprint(job, "ndk", root))
            self.assertEqual(other, incremental.fingerprint({**job, "core": "tyrquake"}, "ndk", root))


if __name__ == "__main__":
    unittest.main()
