from pathlib import Path
import sys
root = Path(sys.argv[1])
edits = {
    "src/include/libplacebo/colorspace.h": [
        ("    // Colorspace transformation metadata\n", "    // Private experimental TPB snapshot; no pointers, frame-owned.\n#define PL_AMBIENT_TPB_TAG 0x41545031u\n    struct pl_ambient_tpb {\n        uint32_t tag;\n        float low[3], high[3];\n        struct pl_ambient_tpb_channel {\n            uint32_t knots[3], degree[3], count;\n            float coef[512];\n        } channel[3];\n    } ambient_tpb;\n    // Colorspace transformation metadata\n"),
        ("    bool nlq_active;\n", "    bool nlq_active;\n    bool ambient_nlq_clamp; // ETSI CCM residual bound present\n"),
        ("    } nlq[3];", "        float residual_limit; // normalized VDR input maximum\n    } nlq[3];"),
    ],
    "src/include/libplacebo/utils/libav_internal.h": [
        ("const float scale = 1.0f / (1 << header->coef_log2_denom);",
         "const float scale = 1.0f / (1ULL << header->coef_log2_denom);"),
        ("    header = av_dovi_get_header(data);\n    mapping = av_dovi_get_mapping(data);\n    color = av_dovi_get_color(data);", "    memset(&out->ambient_tpb, 0, sizeof(out->ambient_tpb));\n    header = av_dovi_get_header(data);\n    mapping = av_dovi_get_mapping(data);\n    color = av_dovi_get_color(data);"),
        ("    if (out->nlq_active) {\n", "    out->ambient_nlq_clamp = out->nlq_active;\n    if (out->nlq_active) {\n"),
        ("            dst->deadzone_threshold = coef_scale_d * (T - 0.5 * S);",
         "            dst->deadzone_threshold = coef_scale_d * (T - 0.5 * S);\n"
         "            dst->residual_limit = coef_scale_d * src->vdr_in_max;"),
    ],
    "src/shaders/colorspace.c": [
        ("void pl_shader_dovi_reshape(pl_shader sh, const struct pl_dovi_metadata *data)", "/* Private experimental Type-3 reconstruction. Validate every coefficient\n * and use the exact tensor basis before any Dolby color conversion. */\n#ifdef PL_HAVE_DOVI\nstatic bool ambient_tpb_reshape(pl_shader sh, const struct pl_dovi_metadata *data)\n{\n    const struct pl_ambient_tpb *t = &data->ambient_tpb;\n    if (t->tag != PL_AMBIENT_TPB_TAG || data->nlq_active)\n        return false;\n    for (int c = 0; c < 3; c++) {\n        const struct pl_ambient_tpb_channel *ch = &t->channel[c];\n        unsigned count = 1;\n        if (!(t->low[c] >= 0 && t->low[c] <= t->high[c] && t->high[c] <= 1))\n            return false;\n        for (int a = 0; a < 3; a++) {\n            if (ch->knots[a] < 2 || ch->knots[a] > 8 ||\n                ch->degree[a] < 1 || ch->degree[a] > 3 ||\n                ch->knots[a] + ch->degree[a] - 1 > 8)\n                return false;\n            count *= ch->knots[a] + ch->degree[a] - 1;\n        }\n        if (ch->count != count || count > 512)\n            return false;\n        for (unsigned i = 0; i < count; i++)\n            if (!isfinite(ch->coef[i]))\n                return false;\n    }\n    ident_t low = sh_var(sh, (struct pl_shader_var) {\n        .var = pl_var_vec3(\"tpb_low\"), .data = t->low,\n    });\n    ident_t high = sh_var(sh, (struct pl_shader_var) {\n        .var = pl_var_vec3(\"tpb_high\"), .data = t->high,\n    });\n    GLSL(\"{ vec3 tp_x = clamp(color.rgb, \" $ \", \" $ \");\\n\"\n         \"vec3 tp_out = vec3(0.0);\\n\", low, high);\n    for (int c = 0; c < 3; c++) {\n        const struct pl_ambient_tpb_channel *ch = &t->channel[c];\n        float knots[3], degree[3];\n        for (int a = 0; a < 3; a++) {\n            knots[a] = ch->knots[a];\n            degree[a] = ch->degree[a];\n        }\n        ident_t n = sh_var(sh, (struct pl_shader_var) {\n            .var = pl_var_vec3(\"tpb_knots\"), .data = knots,\n        });\n        ident_t d = sh_var(sh, (struct pl_shader_var) {\n            .var = pl_var_vec3(\"tpb_degree\"), .data = degree,\n        });\n        ident_t co = sh_var(sh, (struct pl_shader_var) {\n            .var = { .name = \"tpb_coef\", .type = PL_VAR_FLOAT,\n                     .dim_v = 1, .dim_m = 1, .dim_a = ch->count },\n            .data = ch->coef,\n        });\n        GLSL(\"{ ivec3 n=ivec3(\" $ \"); ivec3 d=ivec3(\" $ \");\\n\"\n             \"ivec3 dim=n+d-ivec3(1); vec3 u=tp_x*vec3(n-ivec3(1));\\n\"\n             \"ivec3 base=ivec3(floor(u)); float sum=0.0;\\n\"\n             \"for(int i=0;i<4;i++) for(int j=0;j<4;j++) for(int k=0;k<4;k++){\\n\"\n             \"ivec3 off=ivec3(i,j,k); ivec3 idx=base+off;\\n\"\n             \"if(any(greaterThan(off,d))||any(greaterThanEqual(idx,dim)))continue;\\n\"\n             \"vec3 z=u+vec3(d-idx); vec3 b=vec3(0.0);\\n\"\n             \"for(int a=0;a<3;a++){ float q=z[a]; int deg=d[a];\\n\"\n             \"if(q<=0.0||q>=float(deg+1))continue;\\n\"\n             \"if(deg==1)b[a]=min(q,2.0-q);\\n\"\n             \"else if(deg==2){q=min(q,3.0-q); b[a]=q<=1.0?0.5*q*q:0.75-(q-1.5)*(q-1.5);}\\n\"\n             \"else {q=min(q,4.0-q);float v=2.0-q; b[a]=q<=1.0?q*q*q/6.0:(4.0-6.0*v*v+3.0*v*v*v)/6.0;}\\n\"\n             \"} int pos=(idx.x*dim.y+idx.y)*dim.z+idx.z;\\n\"\n             \"sum+=\" $ \"[pos]*b.x*b.y*b.z; }\\n\"\n             \"tp_out[%d]=clamp(sum,0.0,1.0); }\\n\", n, d, co, c);\n    }\n    GLSL(\"color.rgb=tp_out; }\\n\");\n    return true;\n}\n#endif\n\nvoid pl_shader_dovi_reshape(pl_shader sh, const struct pl_dovi_metadata *data)"),
        ("    sh_describe(sh, \"reshaping\");", "    sh_describe(sh, \"reshaping\");\n    if (ambient_tpb_reshape(sh, data))\n        return;"),
        ("    float offset[3], slope[3], threshold[3];",
         "    float offset[3], slope[3], threshold[3], limit[3];"),
        ("        threshold[c] = data->nlq[c].deadzone_threshold;",
         "        threshold[c] = data->nlq[c].deadzone_threshold;\n"
         "        limit[c] = data->ambient_nlq_clamp ? data->nlq[c].residual_limit : 65536.0f;"),
        ("    // LINEAR_DZ dequantization.", 
         "    ident_t lim = sh_var(sh, (struct pl_shader_var) {\n"
         "        .var = pl_var_vec3(\"nlq_residual_limit\"),\n"
         "        .data = limit,\n"
         "    });\n\n"
         "    // LINEAR_DZ dequantization."),
        ("color.rgb += sign(el_centered) * (abs(el_centered) * $slp + $thr);",
         "color.rgb = clamp(color.rgb + clamp(sign(el_centered) * (abs(el_centered) * $slp + $thr), -$lim, $lim), vec3(0.0), vec3(1.0));"),
    ],
}
# Cache only private, small, non-indexed quad uploads in the actual GLES backend.
# Retain the existing GL error boundary and all caller-owned buffer semantics.
edits["src/opengl/gpu_pass.c"] = [
    ("// For pl_pass.priv\n", """struct vertex_upload_cache {
    size_t size;
    uint8_t data[256];
};

// Return the pending cache size. The caller commits it only after the
// existing GL error boundary; a failed/large upload invalidates old bytes.
static size_t upload_vertex_data(const gl_funcs *gl, struct vertex_upload_cache *cache,
                                 const void *data, size_t size, bool cacheable)
{
    cacheable = cacheable && data && size && size <= sizeof(cache->data);
    if (cacheable && size == cache->size && !memcmp(data, cache->data, size))
        return 0;

    cache->size = 0;
    gl->BufferData(GL_ARRAY_BUFFER, size, data, GL_STREAM_DRAW);
    if (!cacheable)
        return 0;
    memcpy(cache->data, data, size);
    return size;
}

// For pl_pass.priv
"""),
    ("    GLuint index_buffer;\n    GLint *var_locs;\n",
     "    GLuint index_buffer;\n    struct vertex_upload_cache vertex_cache;\n    GLint *var_locs;\n"),
    ("""        // Update VBO and VAO
        pl_buf vert = params->vertex_buf;
        struct pl_buf_gl *vert_gl = vert ? PL_PRIV(vert) : NULL;
        gl->BindBuffer(GL_ARRAY_BUFFER, vert ? vert_gl->buffer : pass_gl->buffer);

        if (!vert) {
            // Update the buffer directly. In theory we could also do a memcmp
            // cache here to avoid unnecessary updates.
            gl->BufferData(GL_ARRAY_BUFFER, pl_vertex_buf_size(params),
                           params->vertex_data, GL_STREAM_DRAW);
        }

        if (pass_gl->vao)
            gl->BindVertexArray(pass_gl->vao);

        uint64_t vert_id = vert ? vert_gl->id : 0;
        size_t vert_offset = vert ? params->buf_offset : 0;
        if (!pass_gl->vao || pass_gl->vao_id != vert_id ||
             pass_gl->vao_offset != vert_offset)
        {
            // We need to update the VAO when the buffer ID or offset changes
            gl_update_va(gpu, pass, vert_offset);
            pass_gl->vao_id = vert_id;
            pass_gl->vao_offset = vert_offset;
        }

        gl_check_err(gpu, "gl_pass_run: update/bind vertex buffer");
""", """        // Update VBO and VAO
        pl_buf vert = params->vertex_buf;
        struct pl_buf_gl *vert_gl = vert ? PL_PRIV(vert) : NULL;
        gl->BindBuffer(GL_ARRAY_BUFFER, vert ? vert_gl->buffer : pass_gl->buffer);

        size_t pending_vertex_cache = 0;
        if (!vert) {
            // Generated fullscreen quads commonly repeat unchanged across
            // frames. Only cache small non-indexed quads in our private VBO.
            bool cacheable = params->vertex_count == 4 &&
                             !params->index_data && !params->index_buf;
            pending_vertex_cache = upload_vertex_data(gl, &pass_gl->vertex_cache,
                params->vertex_data, pl_vertex_buf_size(params), cacheable);
        }

        if (pass_gl->vao)
            gl->BindVertexArray(pass_gl->vao);

        uint64_t vert_id = vert ? vert_gl->id : 0;
        size_t vert_offset = vert ? params->buf_offset : 0;
        if (!pass_gl->vao || pass_gl->vao_id != vert_id ||
             pass_gl->vao_offset != vert_offset)
        {
            // We need to update the VAO when the buffer ID or offset changes
            gl_update_va(gpu, pass, vert_offset);
            pass_gl->vao_id = vert_id;
            pass_gl->vao_offset = vert_offset;
        }

        if (!gl_check_err(gpu, "gl_pass_run: update/bind vertex buffer"))
            pass_gl->vertex_cache.size = 0;
        else if (pending_vertex_cache)
            pass_gl->vertex_cache.size = pending_vertex_cache;
"""),
]

# The pinned VLC libplacebo 5.264.1 contains the exact same GLES upload path.
# Emit its contrib patch from the same three edits used for MPV; do not
# maintain a second copy of the optimization or apply the MPV HDR changes.
def stage_vlc_vertex_cache(contrib):
    import difflib
    import re

    rules = contrib / "rules.mak"
    source = rules.read_text()
    version = "PLACEBO_VERSION := 5.264.1\n"
    anchor = "\t$(APPLY) $(SRC)/libplacebo/0001-vulkan-utils_gen-fix-for-python-3.14.patch\n"
    line = "\t$(APPLY) $(SRC)/libplacebo/ambient-vertex-upload-cache.patch\n"
    if source.count(version) != 1 or source.count(anchor) != 1 or source.count(line) > 1:
        raise SystemExit("Unexpected pinned VLC libplacebo contrib recipe")
    if line in source and anchor + line not in source:
        raise SystemExit("Unexpected VLC libplacebo vertex cache patch order")

    changes = edits["src/opengl/gpu_pass.c"]
    # Context excerpts from v5.264.1, blob ab99615ff516c9319205665295ba2def1108d1b2.
    old_struct = """    gl->DeleteProgram(prog);
    PL_ERR(gpu, "Failed compiling/linking GLSL program");
    return 0;
}

// For pl_pass.priv
struct pl_pass_gl {
    GLuint program;
    GLuint vao;         // the VAO object
    uint64_t vao_id;    // buf_gl.id of VAO
    size_t vao_offset;  // VBO offset of VAO
    GLuint buffer;      // VBO for raw vertex pointers
    GLuint index_buffer;
    GLint *var_locs;
};

void gl_pass_destroy(pl_gpu gpu, pl_pass pass)
{
"""
    old_update = ("            gl_check_err(gpu, \"gl_pass_run: enabling blend\");\n"
                  "        }\n\n" + changes[2][0] +
                  "\n        static const GLenum map_prim[PL_PRIM_TYPE_COUNT] = {\n"
                  "            [PL_PRIM_TRIANGLE_LIST]     = GL_TRIANGLES,\n")
    patch = ["diff --git a/src/opengl/gpu_pass.c b/src/opengl/gpu_pass.c\n",
             "--- a/src/opengl/gpu_pass.c\n", "+++ b/src/opengl/gpu_pass.c\n"]
    offset = 0
    for start, old, selected in ((163, old_struct, changes[:2]),
                                 (614, old_update, changes[2:])):
        new = old
        for before, after in selected:
            if new.count(before) != 1:
                raise SystemExit("Unexpected shared libplacebo vertex cache anchor")
            new = new.replace(before, after, 1)
        old_lines = old.splitlines(keepends=True)
        new_lines = new.splitlines(keepends=True)
        diff = list(difflib.unified_diff(old_lines, new_lines, n=3))
        if len(diff) < 4:
            raise SystemExit("Missing VLC libplacebo vertex cache changes")
        for entry in diff[2:]:
            if entry.startswith("@@ "):
                match = re.fullmatch(r"@@ -(\d+)(,\d+)? \+(\d+)(,\d+)? @@\n", entry)
                if not match:
                    raise SystemExit("Unexpected unified diff header")
                a, ac, b, bc = match.groups()
                entry = f"@@ -{int(a) + start - 1}{ac or ''} +{int(b) + start - 1 + offset}{bc or ''} @@\n"
            patch.append(entry)
        offset += len(new_lines) - len(old_lines)

    # The source-keyed VLC build verifies staged bytes before reuse. Install
    # the complete patch before publishing the recipe that consumes it.
    output = contrib / "ambient-vertex-upload-cache.patch"
    payload = "".join(patch)
    if not output.exists() or output.read_text() != payload:
        output.write_text(payload)
    if line not in source:
        rules.write_text(source.replace(anchor, anchor + line))


if sys.argv[1] == "--stage-vlc-vertex-cache":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: --stage-vlc-vertex-cache <libplacebo contrib directory>")
    stage_vlc_vertex_cache(Path(sys.argv[2]))
    sys.exit(0)

# Validate every anchor before writing any file; repeat builds are no-ops.
staged = {}
for path, changes in edits.items():
    p = root / path
    s = p.read_text()
    for old, new in changes:
        if s.count(new) == 1:
            continue
        if s.count(old) != 1:
            raise SystemExit("libplacebo NLQ anchor mismatch: " + path + ": " + old)
        s = s.replace(old, new, 1)
    staged[p] = s
for p, s in staged.items():
    if p.read_text() != s:
        p.write_text(s)
