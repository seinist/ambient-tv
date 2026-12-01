#!/usr/bin/env python3
"""Compile the actual frame-slot and ring methods against fault-injected Vulkan fixtures."""
import argparse
import os
from pathlib import Path
import shlex
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent
NATIVE = ROOT / "native_melonds"


def block(source, anchor):
    """Extract a uniquely anchored, indentation-delimited C++ method/block."""
    lines = source.splitlines(keepends=True)
    matches = [i for i, line in enumerate(lines) if line.startswith(anchor)]
    if len(matches) != 1:
        raise ValueError(f"Expected one source anchor {anchor!r}, found {len(matches)}")
    first = matches[0]
    indent = anchor[:len(anchor) - len(anchor.lstrip())]
    for i in range(first + 1, len(lines)):
        if lines[i].rstrip() == indent + "}":
            return "".join(lines[first:i + 1])
    raise ValueError(f"Unterminated source block {anchor!r}")


def between(source, first, last):
    start = source.index(first)
    return source[start:source.index(last, start)]


def run(native, sanitize):
    frame = (native / "ambient_vulkan_frame_slot.h").read_text()
    ring = (native / "ambient_vulkan_retro_ring.h").read_text()
    engine = (native / "ambient_melonds_renderer.h").read_text()
    upload = (native / "ambient_vulkan_texture_cache.h").read_text()
    hooks = {
        "ambient_frame_submit_hook.inc": block(frame, "    VkResult submit(VkQueue"),
        "ambient_frame_begin_hook.inc": block(frame, "    VkResult begin(uint64_t"),
        "ambient_frame_idle_hook.inc": block(frame, "    void noteDeviceIdle()") + block(frame, "    bool retirementKnown()"),
        "ambient_frame_slot_discard_hook.inc": block(frame, "    VkResult discard(VulkanQueueHealth*"),
        "ambient_frame_wait_hook.inc": block(frame, "    VkResult wait(uint64_t"),
        "ambient_frame_reset_hook.inc": block(frame, "    VkResult tryReset(") + block(frame, "    void reset(VkResult"),
        "ambient_upload_retired_hook.inc": block(upload, "    VkResult beginAfterRetirement("),
        "ambient_frame_discard_hook.inc": block(ring, "    VkResult discard()"),
        "ambient_ring_reset_hook.inc": block(ring, "    unsigned reclaimRetiredForTeardown(") + block(ring, "    VkResult tryReset()"),
        "ambient_ring_mask_hook.inc": between(ring, "        if(mask_!=mask){", "        interface_->wait_sync_index"),
        "ambient_ring_acquire_hook.inc": between(ring, "        if(slot){\n            slot->frontendLease=false;", "        if(slot&&(slot->image.extent().width"),
        "ambient_ring_resize_hook.inc": between(ring, "        if(slot&&(slot->image.extent().width", "        if(!slot){"),
        "ambient_ring_new_slot_hook.inc": between(ring[ring.index("        if(slot&&(slot->image.extent().width"):], "        if(!slot){", "        const auto r=noteResult(health_->run([&]{return slot->frame.begin("),
        "ambient_ring_allocation_hook.inc": between(ring, "    VkDeviceSize remainingAllocation(", "    VkResult submit() noexcept"),
        "ambient_emulator_queue_idle_hook.inc": block(engine, "    VkResult idle()"),
    }
    flags = ["-std=c++17", "-O1", "-Wall", "-Wextra", "-Werror"]
    if sanitize:
        flags += ["-fsanitize=address,undefined", "-fno-omit-frame-pointer"]
    with tempfile.TemporaryDirectory(prefix="melonds-frame-contract-") as temp:
        build = Path(temp)
        for name, source in hooks.items():
            (build / name).write_text(source)
        for stem in ("ambient_frame_retirement_test", "ambient_frame_discard_test", "ambient_frame_submit_test"):
            exe = build / stem
            cmd = shlex.split(os.environ.get("CXX", "c++"))
            subprocess.run(cmd + flags + ["-I", str(build), "-I", str(native),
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
