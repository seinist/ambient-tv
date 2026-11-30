"""Ensure the audio converter participates in the selected mGBA ELF."""
from pathlib import Path
import tempfile
import unittest

from core_acceleration_audit import audit_acceleration, requirements
from core_hotpath_patches import patched_sources
from core_link_evidence import target_commands


class MgbaLinkedAudioEvidenceTest(unittest.TestCase):
    def test_audio_converter_cannot_be_satisfied_by_unlinked_compile(self):
        audio = "src/platform/libretro/libretro-audio.c"
        for profile in ("baseline", "optimized", "optimized-a57"):
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                rules = requirements("mgba", "arm64-v8a", profile)
                self.assertEqual(rules["libretro_audio_converter"], (audio, ()))
                commands = []
                object_names = []
                for i, (source, macros) in enumerate(rules.values()):
                    obj = f"object{i}.o"
                    args = " ".join("-D" + key + "=" + value for key, value in macros)
                    commands.append(f"clang {args} -c src/{source} -o {obj}\n")
                    if source != audio:
                        object_names.append(obj)
                    else:
                        audio_obj = obj
                prefix = "".join(commands)
                link = "clang -shared " + " ".join(object_names)
                selected, _ = target_commands(prefix + link + " -o core.so\n",
                                              root, root, root / "core.so")
                with self.assertRaisesRegex(ValueError, "libretro_audio_converter"):
                    audit_acceleration(selected, "mgba", "arm64-v8a", profile)
                selected, graph = target_commands(prefix + link + f" {audio_obj} -o core.so\n",
                                                     root, root, root / "core.so")
                self.assertTrue(audit_acceleration(selected, "mgba", "arm64-v8a", profile)["libretro_audio_converter"])
                self.assertIn("src/" + audio, graph["linked_source_files"])
                if profile != "baseline":
                    self.assertIn(audio, patched_sources("mgba", "arm64-v8a", profile))


if __name__ == "__main__":
    unittest.main()
