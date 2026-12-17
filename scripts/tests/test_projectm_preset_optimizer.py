"""Per-pixel code that is the same for every vertex moves to the per-frame code, nothing else."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import projectm_preset_optimizer as optimizer  # noqa: E402


def preset(per_frame, per_pixel, newline="\n"):
    lines = ["[preset00]", "fDecay=0.98", "zoom=1.0"]
    lines += [f"per_frame_{i}={line}" for i, line in enumerate(per_frame, 1)]
    lines += [f"per_pixel_{i}={line}" for i, line in enumerate(per_pixel, 1)]
    lines += ["warp_1=`shader_body", "warp_2=`{ ret = 0; }"]
    return newline.join(lines) + newline


class OptimizerTests(unittest.TestCase):
    def test_vertex_independent_code_moves_to_the_end_of_the_frame(self):
        result = optimizer.optimize(preset(["zoom=1.01", "q1=bass*0.5;"],
                                           ["t = time*0.3 + q1; // spin", "rot = rot + 0.1*sin(t);", "", "zoom=zoom*1.01;"]))
        self.assertNotIn("per_pixel", result)
        self.assertIn("per_frame_3=ambient_pp_t = time * 0.3 + q1;\n", result)
        self.assertIn("per_frame_4=rot = rot + 0.1 * sin ( ambient_pp_t );\n", result)
        self.assertIn("per_frame_5=zoom = zoom * 1.01;\n", result)
        self.assertTrue(result.index("per_frame_5") < result.index("warp_1"))

    def test_statements_continue_across_lines_and_keep_crlf(self):
        result = optimizer.optimize(preset([], ["dx = 0.01", "*sin(time);"], newline="\r\n"))
        self.assertIn("per_frame_1=dx = 0.01 * sin ( time );\r\n", result)

    def test_an_unterminated_last_frame_statement_is_closed_first(self):
        result = optimizer.optimize(preset(["zoom=1.01 // no semicolon"], ["rot = 0.1;"]))
        self.assertIn("per_frame_2=;\nper_frame_3=rot = 0.1;\n", result)

    def test_code_that_can_differ_per_vertex_stays(self):
        for code in (["zoom = 1 + 0.1*rad;"],                      # vertex position
                     ["a = a + 1;", "zoom = 1 + a*0.001;"],        # carried from the previous vertex
                     ["a = rand(10);", "zoom = a;"],               # a new random number per vertex
                     ["q2 = time;"],                               # shared with later code
                     ["megabuf(0) = 1;"],                          # memory
                     ["reg01 = time;"],                            # global register
                     ["a = (b = time);"],                          # nested assignment
                     ["zoom = if(above(time,1), 1, 2); rot = x;"],
                     ["time = time*2;"]):                          # read-only input
            self.assertIsNone(optimizer.optimize(preset(["zoom=1.01;"], code)), code)

    def test_presets_without_per_pixel_code_stay(self):
        self.assertIsNone(optimizer.optimize(preset(["zoom=1.01;"], [])))
        self.assertIsNone(optimizer.optimize(preset(["zoom=1.01;"], ["// only a comment"])))

    def test_motion_values_set_earlier_in_the_vertex_count_as_the_same_for_all(self):
        result = optimizer.optimize(preset([], ["zoom = 1.02;", "sx = zoom;", "sy = zoom;"]))
        self.assertIn("per_frame_2=sx = zoom;", result)


if __name__ == "__main__":
    unittest.main()
