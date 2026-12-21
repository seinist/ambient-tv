#!/usr/bin/env python3
"""Execute production Vulkan frame lifetime code with injected driver outcomes.

Requires a C++17 compiler and Vulkan headers (libvulkan-dev), but no Android SDK,
Vulkan loader or GPU. Actual backend declarations and unchanged function bodies
are compiled; dispatch calls replace the driver, never the synchronization policy.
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
    parser.add_argument("--include", type=Path, action="append", default=[])
    parser.add_argument("--sanitize", action="store_true")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    native = root / "third_party/libretrodroid/src/main/cpp"
    source = (native / "vulkan/vulkanbackend.cpp").read_text()
    jni_source = (native / "libretrodroidjni.cpp").read_text()
    methods = [
        "bool VulkanBackend::createFrameResources(",
        "bool VulkanBackend::allocateBridgeImage(",
        "bool VulkanBackend::ensureSpareFrameBuffer(",
        "bool VulkanBackend::releaseSpareFrameBuffer(",
        "bool VulkanBackend::checkFrameResult(",
        "bool VulkanBackend::waitForFrame(",
        "bool VulkanBackend::waitForSlotFrame(",
        "bool VulkanBackend::waitForNativeSlangFrame(",
        "bool VulkanBackend::canImportBridgeReadFence(",
        "bool VulkanBackend::importBridgeReadFence(",
        "bool VulkanBackend::canExportBridgeWriteFence(",
        "bool VulkanBackend::prepareBridgeWriteFence(",
        "int VulkanBackend::exportBridgeWriteFence(",
        "bool VulkanBackend::waitForDeviceIdle(",
        "bool VulkanBackend::canRetireFrameSlots(",
        "bool VulkanBackend::retireFrameSlot(",
        "bool VulkanBackend::prepareForShutdown(",
        "bool VulkanBackend::clearFrameImage(",
        "bool VulkanBackend::clearSlotImage(",
        "bool VulkanBackend::destroyFrameBuffer(",
        "bool VulkanBackend::ensureFrameBuffer(",
        "bool VulkanBackend::createNativePresentFences(",
        "bool VulkanBackend::waitNativePresentFence(",
        "bool VulkanBackend::prepareNativePresentFence(",
        "void VulkanBackend::recordNativePresentResult(",
        "bool VulkanBackend::completeNativePresentFences(",
        "bool VulkanBackend::canRetireNativeWsi(",
        "bool VulkanBackend::ensureNativeAcquireSemaphore(",
        "bool VulkanBackend::drainNativeAcquireSignals(",
        "bool VulkanBackend::destroyNativeSdrSwapchain(",
        "void VulkanBackend::disableNativeSdrSwapchain(",
        "bool VulkanBackend::ensureNativeSdrSwapchain(",
        "bool VulkanBackend::canReleasePrimaryBridge(",
        "bool VulkanBackend::releasePrimaryBridgeForNative(",
        "bool VulkanBackend::canPresentWithoutPrimary(",
        "bool VulkanBackend::materializeRetainedBridge(",
        "bool VulkanBackend::presentFrame(",
        "bool VulkanBackend::beginCoreFrame(",
        "bool VulkanBackend::prepareCoreStateAccess(",
        "bool VulkanBackend::waitForCoreSyncIndex(",
        "bool VulkanBackend::completeDuplicateFrame(",
        "uint32_t VulkanBackend::callbackGetSyncIndex(",
        "uint32_t VulkanBackend::callbackGetSyncIndexMask(",
        "void VulkanBackend::callbackWaitSyncIndex(",
        "void VulkanBackend::destroyCoreDevice(",
        "void VulkanBackend::shutdown(",
        "bool VulkanBackend::setNativeSdrSurface(",
        "void VulkanBackend::setNativeOutputTransfer(",
        "void VulkanBackend::setNativeCoreSourceTransfer(",
        "bool VulkanBackend::setNativeShaderPresetPath(",
        "void VulkanBackend::setPreferFp16Frame(",
        "void VulkanBackend::disableFp16Frame(",
    ]
    with tempfile.TemporaryDirectory(prefix="ambient-vulkan-sync-") as temporary:
        work = Path(temporary)
        (work / "android").mkdir()
        (work / "android/hardware_buffer.h").write_text(
            "#pragma once\n#include <cstdint>\nstruct AHardwareBuffer;\n"
            "struct AHardwareBuffer_Desc { uint32_t width, height, layers, format; uint64_t usage; uint32_t stride; };\n"
            "constexpr uint32_t AHARDWAREBUFFER_FORMAT_R16G16B16A16_FLOAT = 0x16;\n"
            "constexpr uint32_t AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM = 1;\n"
            "constexpr uint32_t AHARDWAREBUFFER_FORMAT_R5G6B5_UNORM = 4;\n"
            "constexpr uint32_t AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM = 0x2b;\n"
            "constexpr uint64_t AHARDWAREBUFFER_USAGE_PROTECTED_CONTENT = 1ull << 14;\n"
            "constexpr uint64_t AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE = 1ull << 8;\n"
            "constexpr uint64_t AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT = 1ull << 9;\n"
            "int AHardwareBuffer_allocate(const AHardwareBuffer_Desc*, AHardwareBuffer**);\n"
            "void AHardwareBuffer_release(AHardwareBuffer*);\n"
            "void AHardwareBuffer_acquire(AHardwareBuffer*);\n"
            "void AHardwareBuffer_describe(const AHardwareBuffer*, AHardwareBuffer_Desc*);\n")
        (work / "android/native_window.h").write_text(
            "#pragma once\nstruct ANativeWindow;\nvoid ANativeWindow_release(ANativeWindow*);\n"
            "int ANativeWindow_getWidth(ANativeWindow*);\nint ANativeWindow_getHeight(ANativeWindow*);\n")
        (work / "android/log.h").write_text("#pragma once\n")
        (work / "vulkan_sync_under_test.h").write_text("\n".join(
            cpp_function(source, signature) for signature in methods))
        frontend = (native / "libretrodroid.cpp").read_text()
        if frontend.count("core->retro_run();") != 1:
            raise RuntimeError("Every core run must pass through the sync-index reservation boundary")
        # Verify the actual integration call sites, not only the isolated gate.
        for signature in ("void LibretroDroid::step(", "void LibretroDroid::stepForNetplay("):
            body = cpp_function(frontend, signature)
            if "beginNativeStep();" not in body:
                raise RuntimeError("Normal emulation must preserve confirmed WSI generation")
        for signature, call, mutation in (
            ("bool LibretroDroid::unserializeStateWithPolicy(", "attemptStateLoad(", True),
            ("bool LibretroDroid::showRewindState(", "core->retro_unserialize(", True),
            ("void LibretroDroid::reset(", "core->retro_reset(", True),
            ("void LibretroDroid::step(", "core->retro_unserialize(", True),
            ("void LibretroDroid::step(", "core->retro_serialize(", False),
            ("int64_t LibretroDroid::previewRewind(", "core->retro_serialize(", False),
            ("std::pair<int8_t*, size_t> LibretroDroid::serializeState(", "core->retro_serialize(", False),
        ):
            body = cpp_function(frontend, signature)
            guard = f"prepareCoreStateAccess({str(mutation).lower()})"
            if guard not in body or body.index(guard) > body.index(call):
                raise RuntimeError(f"Missing core state barrier before {call} in {signature}")
        (work / "vulkan_error_boundary_under_test.h").write_text("\n".join(
            cpp_function(frontend, signature) for signature in (
                "void LibretroDroid::runCoreFrame(",
                "void LibretroDroid::checkVulkanFrameError(",
                "void LibretroDroid::checkCoreShutdown(",
            )))
        # Compile the exact production publication boundaries, independently
        # of Android WSI and shader dispatch. A false result must keep the
        # producer's allocation pinned even if native WSI is disabled.
        software_present = cpp_function(source, "bool VulkanBackend::presentSoftwareFrame(")
        entry_start = software_present.index("    invalidateNativeFrame();")
        entry_end = software_present.index("    // The software ABI supplies", entry_start)
        retire_start = software_present.index("    // On device loss, keep the imported source pinned")
        retire_end = software_present.index("    if (!recorded ||", retire_start)
        (work / "software_present_entry_under_test.h").write_text(
            software_present[entry_start:entry_end])
        (work / "software_present_retire_under_test.h").write_text(
            software_present[retire_start:retire_end])
        recovery = cpp_function(source, "bool VulkanBackend::recoverSoftwareWsiOutOfDate(")
        (work / "software_wsi_recovery_under_test.h").write_text(
            recovery[recovery.index("{")+1:recovery.rindex("}")])
        # These two call sites must run before acquisition ownership begins,
        # or after fence/foreign-release retirement, respectively.
        acquire_recovery = "if (acquired == VK_ERROR_OUT_OF_DATE_KHR) return recoverSoftwareWsiOutOfDate();"
        present_recovery = "if (recorded && presented == VK_ERROR_OUT_OF_DATE_KHR) return recoverSoftwareWsiOutOfDate();"
        if not (software_present.index(acquire_recovery) < software_present.index("nativeAcquireState.markAcquired(0)")
                and software_present.index(present_recovery) > software_present.index("source->retireRead(true)")
                and software_present.index("softwareWsiRecoveryAttempted = false;") > software_present.index(present_recovery)):
            raise RuntimeError("Unsafe software WSI recovery integration")
        normalizer = cpp_function(source, "bool VulkanBackend::setSoftwareNormalizerPath(")
        (work / "software_normalizer_under_test.h").write_text(
            normalizer[normalizer.index("{")+1:normalizer.rindex("}")])
        preset = cpp_function(source, "bool VulkanBackend::setNativeShaderPresetPath(")
        cleanup_start = preset.index("    if (softwareCanonical.image() || softwareNormalizer.ready())")
        cleanup_end = preset.index("#endif", cleanup_start)
        if not (preset.index("nativeSlang.releaseGpu();") < cleanup_start
                and preset.index("destroyNativeSdrSwapchain()") < cleanup_start
                and cleanup_end < preset.index("nativeSlang.setPresetPath(path);")):
            raise RuntimeError("Software canonical image must outlive the old shader chain")
        (work / "software_preset_cleanup_under_test.h").write_text(
            preset[cleanup_start:cleanup_end])
        resize_start = software_present.index("    if (softwareCanonical.image() &&")
        resize_end = software_present.index("    if (!nativeSlang.ensure(", resize_start)
        (work / "software_canonical_resize_under_test.h").write_text(
            software_present[resize_start:resize_end])
        shader_end = software_present.index("    const bool normalize =", resize_end)
        if not (software_present.index("invalidateNativeFrame();") < resize_end <
                shader_end < software_present.index("nativeAcquireState.markAcquired(0)")):
            raise RuntimeError("Software shader admission must revoke old proof before acquiring WSI")
        (work / "software_shader_admission_under_test.h").write_text(
            software_present[resize_end:shader_end])
        preflight = cpp_function(source, "bool VulkanBackend::softwareProbeRejectsSource(")
        (work / "software_probe_preflight_under_test.h").write_text(
            preflight[preflight.index("{")+1:preflight.rindex("}")])
        video_source = (native / "video.cpp").read_text()
        cpu_upload = cpp_function(video_source, "bool Video::queueSoftwareSourceFrame(")
        gles_upload = cpp_function(video_source, "void Video::presentGlesVulkanFrame(")
        renderer_source = (native / "renderers/es3/imagerendereres3.cpp").read_text()
        mapped_upload = cpp_function(renderer_source, "bool ImageRendererES3::finishSoftwareFramebuffer(")
        pool_source = (native / "renderers/es3/softwareahbframes.h").read_text()
        pool_finish = cpp_function(pool_source, "bool finish(bool publishFrame, Consumer")
        if not (
            cpu_upload.index("!backend.softwareProbeRejectsSource(width,height,transfer)") <
                cpu_upload.index("renderer->copySoftwareFramebuffer(") <
                cpu_upload.index("backend.invalidateNativeFrame()")
            and gles_upload.index("backend.softwareProbeRejectsSource(width,height,0)") <
                gles_upload.index("!glesVulkanSource.copy(") <
                gles_upload.index("backend.invalidateNativeFrame()")
            and mapped_upload.index("!backend.softwareProbeRejectsSource(") <
                mapped_upload.index("sharedFrames.finish(publishFrame, consume, &context)") <
                mapped_upload.index("if (publishFrame && backend.softwareOutputActive()")
            and pool_finish.index("slot.unlockForGpu(selected, consumer != nullptr)") <
                pool_finish.index("consumer(context, slot.buffer")
        ):
            raise RuntimeError("Probe budget preflight must precede copies/fence waits and preserve invalidation")
        # Preserve the actual C++ include scope. Including the exception header
        # inside namespace libretrodroid creates a different nested type even
        # when changing the catch spelling would make that JNI unit compile.
        prefix = jni_source[:jni_source.index("JNIEXPORT ")]
        scope_lines = [line for line in prefix.splitlines() if line.strip() in {
            '#include "utils/libretrodroidexception.h"',
            'namespace libretrodroid {', 'extern "C" {', '}',
        }]
        jni_methods = [
            "JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_LibretroDroid_step(",
            "JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_LibretroDroid_stepForNetplay(",
        ]
        (work / "vulkan_jni_boundaries_under_test.h").write_text(
            "\n".join(scope_lines) + "\n" +
            "\n".join(cpp_function(jni_source, signature) for signature in jni_methods) +
            "\n}\n}\n")
        thrower = work / "vulkan_jni_thrower.cpp"
        thrower.write_text(
            '#include "utils/libretrodroidexception.h"\n'
            'void throwProductionVulkanError() {\n'
            '    throw ::libretrodroid::LibretroDroidError("Vulkan frame failed", -1);\n}\n')
        binary = work / "vulkan-sync-test"
        command = shlex.split(os.environ.get("CXX", "c++")) + [
            "-std=c++17", "-O1", "-g", "-Wall", "-Wextra", "-Werror",
            "-Wno-missing-field-initializers", "-Wno-unused-parameter", "-Wno-error=extra", "-pthread",
            "-I", str(work), "-I", str(native),
            "-I", str(native / "libretro/libretro-common/include"),
        ]
        for include in args.include:
            command += ["-I", str(include)]
        if args.sanitize:
            command += ["-fsanitize=address,undefined", "-fno-omit-frame-pointer", "-no-pie"]
        command += ["-include", "stdexcept"]
        subprocess.run(command + [str(root / "scripts/native_game_vulkan_sync_test.cpp"),
            str(native / "utils/libretrodroidexception.cpp"), "-o", str(binary)], check=True)
        # Fault queues are finite. A policy regression must fail this host test,
        # not leave CI waiting for a fabricated permanently stalled driver.
        subprocess.run([str(binary)], check=True, timeout=20)
        publication_binary = work / "software-publication-test"
        subprocess.run(command + [str(root / "scripts/native_game_software_publication_test.cpp"),
            "-o", str(publication_binary)], check=True)
        subprocess.run([str(publication_binary)], check=True, timeout=20)
        jni_binary = work / "vulkan-jni-test"
        subprocess.run(command + [str(root / "scripts/native_game_jni_error_test.cpp"),
            str(thrower), str(native / "utils/libretrodroidexception.cpp"),
            "-o", str(jni_binary)], check=True)
        subprocess.run([str(jni_binary)], check=True, timeout=20)

        (work / "external_fence_export_under_test.h").write_text(cpp_function(
            (native / "video.cpp").read_text(), "int Video::exportExternalReadFence("))
        fence_binary = work / "external-fence-export-test"
        subprocess.run(command + [str(root / "scripts/native_game_external_fence_export_test.cpp"),
            "-o", str(fence_binary)], check=True)
        subprocess.run([str(fence_binary)], check=True, timeout=20)

        (work / "write_fence_methods.h").write_text("\n\n".join(cpp_function(
            (native / "video.cpp").read_text(), signature) for signature in (
                "bool Video::canImportExternalWriteFence(", "bool Video::importExternalWriteFence(")))
        write_fence_binary = work / "external-write-fence-test"
        subprocess.run(command + [str(root / "scripts/native_game_external_write_fence_test.cpp"),
            "-o", str(write_fence_binary)], check=True)
        subprocess.run([str(write_fence_binary)], check=True, timeout=20)

        external_binary = work / "external-frame-lease-test"
        subprocess.run(command + [str(root / "scripts/native_game_external_frame_test.cpp"),
            "-o", str(external_binary)], check=True)
        subprocess.run([str(external_binary)], check=True, timeout=20)

        slots_binary = work / "external-frame-slots-test"
        subprocess.run(command + [str(root / "scripts/native_game_external_frame_slots_test.cpp"),
            "-o", str(slots_binary)], check=True)
        subprocess.run([str(slots_binary)], check=True, timeout=20)

        accounting_binary = work / "external-frame-accounting-test"
        subprocess.run(command + [str(root / "scripts/native_game_external_frame_accounting_test.cpp"),
            "-o", str(accounting_binary)], check=True)
        subprocess.run([str(accounting_binary)], check=True, timeout=20)

        access_binary = work / "external-frame-access-test"
        subprocess.run(command + [str(root / "scripts/native_game_external_frame_access_test.cpp"),
            "-o", str(access_binary)], check=True)
        subprocess.run([str(access_binary)], check=True, timeout=20)

        budget_binary = work / "vulkan-color-budget-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_color_budget_test.cpp"),
            "-o", str(budget_binary)], check=True)
        subprocess.run([str(budget_binary)], check=True, timeout=20)

        format_binary = work / "vulkan-format-cache-test"
        subprocess.run(command + [str(root / "scripts/native_game_vulkan_format_cache_test.cpp"),
            "-o", str(format_binary)], check=True)
        subprocess.run([str(format_binary)], check=True, timeout=20)

        bridge_sync_binary = work / "vulkan-bridge-sync-state-test"
        subprocess.run(command + [str(root / "scripts/native_game_vulkan_bridge_sync_state_test.cpp"),
            "-o", str(bridge_sync_binary)], check=True)
        subprocess.run([str(bridge_sync_binary)], check=True, timeout=20)

        bridge_image_binary = work / "vulkan-bridge-image-test"
        subprocess.run(command + [str(root / "scripts/native_game_vulkan_bridge_image_test.cpp"),
            "-o", str(bridge_image_binary)], check=True)
        subprocess.run([str(bridge_image_binary)], check=True, timeout=20)

        bridge_budget_binary = work / "vulkan-bridge-budget-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_bridge_budget_test.cpp"),
            "-o", str(bridge_budget_binary)], check=True)
        subprocess.run([str(bridge_budget_binary)], check=True, timeout=20)

        wsi_acquire_binary = work / "vulkan-wsi-acquire-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_wsi_acquire_test.cpp"),
            "-o", str(wsi_acquire_binary)], check=True)
        subprocess.run([str(wsi_acquire_binary)], check=True, timeout=20)

        wsi_state_binary = work / "vulkan-wsi-acquire-state-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_wsi_acquire_state_test.cpp"),
            "-o", str(wsi_state_binary)], check=True)
        subprocess.run([str(wsi_state_binary)], check=True, timeout=20)

        present_fence_binary = work / "vulkan-present-fence-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_present_fences_test.cpp"),
            "-o", str(present_fence_binary)], check=True)
        subprocess.run([str(present_fence_binary)], check=True, timeout=20)

        slang_history_binary = work / "vulkan-slang-history-use-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_slang_history_use_test.cpp"),
            "-o", str(slang_history_binary)], check=True)
        subprocess.run([str(slang_history_binary)], check=True, timeout=20)

        core_sync_binary = work / "vulkan-core-sync-indices-test"
        subprocess.run(command + ["-I", str(native / "vulkan"),
            str(root / "scripts/native_game_vulkan_core_sync_indices_test.cpp"),
            "-o", str(core_sync_binary)], check=True)
        subprocess.run([str(core_sync_binary)], check=True, timeout=20)

        alternate_binary = work / "vulkan-alternate-policy-test"
        subprocess.run(command + [str(root / "scripts/native_game_vulkan_alternate_policy_test.cpp"),
            "-o", str(alternate_binary)], check=True)
        subprocess.run([str(alternate_binary)], check=True, timeout=20)


if __name__ == "__main__":
    main()
