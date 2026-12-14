#!/usr/bin/env python3
"""Exercise the actual Slang sampled-source capability cache without Vulkan.

Only a C++17 compiler is required. The exact production method bodies are
compiled against a fake C-API dispatch; no shader assets, GPU or loader.
"""
import argparse
import os
from pathlib import Path
import shlex
import subprocess
import tempfile

from test_game_vulkan_presentation import cpp_function


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sanitize", action="store_true")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    pipeline = (root / "scripts/native_libretro_vulkan/vulkanslangpipeline.cpp").read_text()
    header = (root / "scripts/native_libretro_vulkan/vulkanslangpipeline.h").read_text()
    with tempfile.TemporaryDirectory(prefix="ambient-sampled-source-") as directory:
        work = Path(directory)
        for signature, name in (
            ("bool VulkanSlangPipeline::supportsSampledOnlySource(", "sampled_source_under_test.h"),
            ("void VulkanSlangPipeline::releaseGpu(", "sampled_reset_under_test.h"),
        ):
            method = cpp_function(pipeline, signature)
            (work / name).write_text(method[method.index("{")+1:method.rindex("}")])
        probe = cpp_function(header, "bool rejectsProbeSource(")
        (work / "slang_probe_rejection_under_test.h").write_text(probe[probe.index("{")+1:probe.rindex("}")])
        ensure = cpp_function(pipeline, "bool VulkanSlangPipeline::ensure(")
        prefix_end = ensure.index("    if (instance == VK_NULL_HANDLE")
        limit_start = ensure.index("    const DeviceLimitKey deviceKey")
        limit_end = ensure.index("    // Reject a known oversized", limit_start)
        preflight_start = ensure.index("    if (!rejectedReflection.allows(")
        preflight_end = ensure.index("    if (!isRegular(presetPath)", preflight_start)
        reflection_start = ensure.index("    if (!graphBudget.acceptsReflection(")
        for name, body in (
            ("slang_admission_prefix_under_test.h", ensure[ensure.index("{")+1:prefix_end]),
            ("slang_device_limit_under_test.h", ensure[limit_start:limit_end]),
            ("slang_admission_preflight_under_test.h", ensure[preflight_start:preflight_end]),
            ("slang_admission_reflection_under_test.h", ensure[reflection_start:ensure.rindex("}")]),
        ):
            (work / name).write_text(body)
        record = cpp_function(pipeline, "bool VulkanSlangPipeline::record(")
        (work / "slang_record_admission_under_test.h").write_text(
            record[record.index("{")+1:record.index("    libra_image_vk_t source")])
        binary = work / "sampled-source-test"
        command = shlex.split(os.environ.get("CXX", "c++")) + [
            "-std=c++17", "-O1", "-Wall", "-Wextra", "-Werror",
            "-I", str(work), "-I", str(root / "scripts/native_libretro_vulkan"),
            str(root / "scripts/native_game_vulkan_sampled_source_test.cpp"),
            "-o", str(binary),
        ]
        if args.sanitize:
            command += ["-fsanitize=address,undefined", "-fno-omit-frame-pointer"]
        subprocess.run(command, check=True, cwd=root)
        subprocess.run([str(binary)], check=True, timeout=20)


if __name__ == "__main__":
    main()
