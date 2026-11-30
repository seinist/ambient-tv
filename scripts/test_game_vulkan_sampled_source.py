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
    with tempfile.TemporaryDirectory(prefix="ambient-sampled-source-") as directory:
        work = Path(directory)
        for signature, name in (
            ("bool VulkanSlangPipeline::supportsSampledOnlySource(", "sampled_source_under_test.h"),
            ("void VulkanSlangPipeline::releaseGpu(", "sampled_reset_under_test.h"),
        ):
            method = cpp_function(pipeline, signature)
            (work / name).write_text(method[method.index("{")+1:method.rindex("}")])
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
