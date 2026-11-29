#!/usr/bin/env python3
"""Stage a test-only endpoint-coded RPU writer in an isolated FFmpeg checkout.

Never invoke in the Android build. Reuses the pinned writer's framing, CRC,
emulation prevention, and DM metadata; only the mapping syntax is substituted.
"""
from pathlib import Path
import sys

p = Path(sys.argv[1]) / "libavcodec/dovi_rpuenc.c"
s = p.read_text()
old = """                    if (curve->poly_order[i] == 1)
                        put_bits(pb, 1, 0); /* linear_interp_flag */"""
new = """                    if (curve->poly_order[i] == 1) {
                        /* Test fixtures use c0 for this endpoint's delta,
                         * c1 for the final delta (last piece only). */
                        put_bits(pb, 1, ambient_test_endpoint_mode);
                        if (ambient_test_endpoint_mode) {
                            ambient_test_put_endpoint(pb, hdr, curve->poly_coef[i][0]);
                            if (i == curve->num_pivots - 2)
                                ambient_test_put_endpoint(pb, hdr, curve->poly_coef[i][1]);
                            break;
                        }
                    }"""
if s.count(old) != 1:
    raise SystemExit("Pinned endpoint fixture writer anchor mismatch")
anchor = "static inline void put_ue_coef("
if s.count(anchor) != 1:
    raise SystemExit("Pinned endpoint fixture declaration anchor mismatch")
s = s.replace(anchor, """static int ambient_test_endpoint_mode;
void ambient_test_set_endpoint_mode(int enabled);
void ambient_test_set_endpoint_mode(int enabled)
{
    ambient_test_endpoint_mode = !!enabled;
}

""" + anchor, 1)
# Insert after the ordinary unsigned writer so signed IEEE float deltas
# can be authored without changing any production encoder syntax.
helper_anchor = "static inline void put_se_coef("
if s.count(helper_anchor) != 1:
    raise SystemExit("Pinned endpoint fixture coefficient anchor mismatch")
s = s.replace(helper_anchor, """static void ambient_test_put_endpoint(PutBitContext *pb,
                                      const AVDOVIRpuDataHeader *hdr, int64_t coef)
{
    if (hdr->coef_data_type == RPU_COEFF_FLOAT) {
        union { uint32_t bits; float value; } f;
        f.value = coef / (float)(INT64_C(1) << hdr->coef_log2_denom);
        put_bits63(pb, 32, f.bits);
    } else {
        put_ue_coef(pb, hdr, coef);
    }
}

""" + helper_anchor, 1)
p.write_text(s.replace(old, new, 1))
