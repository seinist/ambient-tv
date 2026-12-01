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
