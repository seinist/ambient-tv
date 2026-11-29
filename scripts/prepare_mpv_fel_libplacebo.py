from pathlib import Path
import sys
root = Path(sys.argv[1])
edits = {
    "src/include/libplacebo/colorspace.h": [
        ("    bool nlq_active;\n", "    bool nlq_active;\n    bool ambient_nlq_clamp; // ETSI CCM residual bound present\n"),
        ("    } nlq[3];", "        float residual_limit; // normalized VDR input maximum\n    } nlq[3];"),
    ],
    "src/include/libplacebo/utils/libav_internal.h": [
        ("const float scale = 1.0f / (1 << header->coef_log2_denom);",
         "const float scale = 1.0f / (1ULL << header->coef_log2_denom);"),
        ("    if (out->nlq_active) {\n", "    out->ambient_nlq_clamp = out->nlq_active;\n    if (out->nlq_active) {\n"),
        ("            dst->deadzone_threshold = coef_scale_d * (T - 0.5 * S);",
         "            dst->deadzone_threshold = coef_scale_d * (T - 0.5 * S);\n"
         "            dst->residual_limit = coef_scale_d * src->vdr_in_max;"),
    ],
    "src/shaders/colorspace.c": [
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
