"""Exercise the exact staged libplacebo GLES VBO code with a modeled GL driver."""
import ast
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
STAGER = ROOT / "scripts/prepare_mpv_fel_libplacebo.py"


def gles_edits():
    for node in ast.parse(STAGER.read_text()).body:
        if not isinstance(node, ast.Assign) or len(node.targets) != 1:
            continue
        target = node.targets[0]
        if (isinstance(target, ast.Subscript) and isinstance(target.value, ast.Name)
                and target.value.id == "edits" and isinstance(target.slice, ast.Constant)
                and target.slice.value == "src/opengl/gpu_pass.c"):
            return ast.literal_eval(node.value)
    raise AssertionError("Missing pinned GLES upload edits")


class VertexUploadCacheTest(unittest.TestCase):
    def test_exact_vbo_path(self):
        changes = gles_edits()
        helper = changes[0][1].split("// For pl_pass.priv\n")[0]
        member = changes[1][1]
        update = changes[2][1]
        source = r'''
#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#define GL_ARRAY_BUFFER 0x8892
#define GL_STREAM_DRAW 0x88E0
#define PL_PRIV(x) (x)
typedef unsigned GLuint;
typedef int GLint;
typedef struct {
    void (*BufferData)(unsigned, size_t, const void *, unsigned);
    void (*BindBuffer)(unsigned, unsigned);
    void (*BindVertexArray)(unsigned);
} gl_funcs;
''' + helper + r'''
struct pl_pass_gl {
    GLuint buffer, vao;
    uint64_t vao_id;
    size_t vao_offset;
''' + member + r'''
};
struct pl_buf_gl { unsigned buffer; uint64_t id; };
typedef struct pl_buf_gl *pl_buf;
struct run {
    pl_buf vertex_buf, index_buf;
    const void *vertex_data, *index_data;
    size_t size, buf_offset;
    unsigned vertex_count;
};
static unsigned bound, calls, vao_changes, errors;
static size_t gpu_size;
static uint8_t gpu_bytes[512];
static bool fail_upload, pending_error;
static size_t pl_vertex_buf_size(const struct run *p) { return p->size; }
static void bind_buffer(unsigned target, unsigned buffer) {
    assert(target == GL_ARRAY_BUFFER && (buffer == 1 || buffer == 2));
    bound = buffer;
}
static void bind_vao(unsigned vao) { assert(vao == 7); }
static void buffer_data(unsigned target, size_t size, const void *data, unsigned usage) {
    assert(target == GL_ARRAY_BUFFER && usage == GL_STREAM_DRAW && bound == 1);
    assert(size <= sizeof(gpu_bytes));
    ++calls;
    if (fail_upload) { fail_upload = false; pending_error = true; return; }
    gpu_size = size;
    if (data) memcpy(gpu_bytes, data, size);
}
static void gl_update_va(int gpu, int pass, size_t offset) {
    (void) gpu; (void) pass; (void) offset;
    ++vao_changes;
}
static bool gl_check_err(int gpu, const char *label) {
    (void) gpu; assert(label);
    if (!pending_error) return true;
    pending_error = false;
    ++errors;
    return false;
}
static const gl_funcs funcs = { buffer_data, bind_buffer, bind_vao };
static void update(struct pl_pass_gl *pass_gl, const struct run *params) {
    const gl_funcs *gl = &funcs;
    int gpu = 0, pass = 0;
''' + update + r'''
}
int main(void) {
    uint8_t data[512]; memset(data, 0x42, sizeof(data));
    struct pl_pass_gl p = { .buffer = 1, .vao = 7 };
    struct pl_buf_gl external = { .buffer = 2, .id = 19 };
    struct run r = { .vertex_data = data, .size = 64, .vertex_count = 4 };
    update(&p, &r); assert(calls == 1 && p.vertex_cache.size == 64);
    for (unsigned i = 0; i < 1000; ++i) update(&p, &r);
    assert(calls == 1 && vao_changes == 0);
    r.vertex_buf = &external; r.buf_offset = 16;
    update(&p, &r); assert(calls == 1 && vao_changes == 1 && p.vertex_cache.size == 64);
    r.vertex_buf = NULL; r.buf_offset = 0;
    update(&p, &r); assert(calls == 1 && vao_changes == 2 && bound == 1);
    data[1] = 0x99;
    fail_upload = true; update(&p, &r); assert(calls == 2 && errors == 1 && !p.vertex_cache.size);
    update(&p, &r); assert(calls == 3 && p.vertex_cache.size == 64);
    pending_error = true; update(&p, &r); assert(calls == 3 && errors == 2 && !p.vertex_cache.size);
    update(&p, &r); assert(calls == 4 && p.vertex_cache.size == 64);
    uint32_t rng = 12431;
    for (unsigned i = 0; i < 20000; ++i) {
        rng = rng * 1664525u + 1013904223u;
        r.size = 1 + (rng % sizeof(data));
        r.vertex_count = (rng & 8) ? 4 : 6;
        r.index_data = (rng & 16) ? data : NULL;
        r.index_buf = (rng & 32) ? &external : NULL;
        if (rng & 64) data[rng % r.size] ^= (uint8_t) rng;
        bool eligible = r.vertex_count == 4 && !r.index_data && !r.index_buf && r.size <= 256;
        bool hit = eligible && p.vertex_cache.size == r.size && !memcmp(p.vertex_cache.data, data, r.size);
        unsigned before = calls;
        update(&p, &r);
        assert(calls == before + !hit && gpu_size == r.size && !memcmp(gpu_bytes, data, r.size));
        assert(p.vertex_cache.size == (eligible ? r.size : 0));
        before = calls;
        update(&p, &r);
        assert(calls == before + !eligible);
    }
    r.vertex_count = 4; r.index_data = NULL; r.index_buf = NULL;
    r.size = 0; update(&p, &r); assert(!p.vertex_cache.size);
    r.size = 64; r.vertex_data = NULL; update(&p, &r); assert(!p.vertex_cache.size);
    r.vertex_data = data; update(&p, &r); assert(p.vertex_cache.size == 64);
    printf("40000 geometry draws + 1000 stable draws + external/VAO/error cases passed\n");
}
'''
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "fixture.c"
            exe = Path(tmp) / "fixture"
            path.write_text(source)
            subprocess.run([os.environ.get("CC", "cc"), "-std=c11", "-O2", "-Wall", "-Wextra",
                            "-Werror", "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True)


if __name__ == "__main__":
    unittest.main()
