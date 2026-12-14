#!/usr/bin/env python3
"""Exercise production native raster methods against deterministic command sinks."""
import argparse
import os
from pathlib import Path
import shlex
import subprocess
import tempfile

from test_melonds_frame_contract import block

NATIVE = Path(__file__).resolve().parent / "native_melonds"


def run(native, sanitize):
    raster = (native / "ambient_vulkan_raster.h").read_text()
    targets = (native / "ambient_vulkan_2d_targets.h").read_text()
    inputs = (native / "ambient_vulkan_2d_inputs.h").read_text()
    aux = (native / "ambient_vulkan_aux_inputs.h").read_text()
    hooks = {
        "ambient_raster_record_hook.inc": block(raster, "    bool record(VkCommandBuffer"),
        "ambient_background_batch_hook.inc": block(targets, "    VkResult recordBackgrounds("),
        "ambient_background_extent_hook.inc": block(targets, "    static VkExtent2D backgroundExtent("),
        "ambient_input_row_batch_hook.inc": (
            "    struct RowUpload {unsigned first,last;const void* data;};\n"
            + block(inputs, "    VkResult uploadLayerRows(")
            + "    template<size_t Capacity>\n"
            + block(inputs, "    VkResult uploadRowBatch(")
        ),
        "ambient_aux_dirty_batch_hook.inc": block(aux, "    VkResult updateDirtyRows("),
        "ambient_palette_batch_hook.inc": (
            "    template<unsigned ExtendedRows>\n"
            + block(inputs, "    VkResult updatePalettePlan(")
        ),
        "ambient_update_vram_batch_hook.inc": (
            "    template<class Word>\n"
            + block(inputs, "    VkResult updateVram(")
        ),
    }
    flags = ["-std=c++17", "-O1", "-Wall", "-Wextra", "-Werror"]
    if sanitize:
        flags += ["-fsanitize=address,undefined", "-fno-omit-frame-pointer"]
    compiler = shlex.split(os.environ.get("CXX", "c++"))
    with tempfile.TemporaryDirectory(prefix="melonds-raster-contract-") as temp:
        build = Path(temp)
        for name, source in hooks.items():
            (build / name).write_text(source)
        for stem in ("ambient_raster_record_test", "ambient_2d_batch_test",
                     "ambient_input_row_batch_test"):
            exe = build / stem
            subprocess.run(compiler + flags + ["-I", str(build), "-I", str(native),
                           str(native / (stem + ".cpp")), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sanitize", action="store_true")
    parser.add_argument("--native-dir", type=Path, default=NATIVE)
    args = parser.parse_args()
    run(args.native_dir, args.sanitize)


if __name__ == "__main__":
    main()
