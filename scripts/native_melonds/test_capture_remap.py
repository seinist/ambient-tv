#!/usr/bin/env python3
"""Exercise the actual candidate engine patch with an isolated VRAM fixture."""
import ast
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent


def main():
    source = ast.parse((ROOT / "scripts/core_melonds_vulkan_wrapper.py").read_text())
    assignments = [
        ast.literal_eval(node.value)
        for node in source.body
        if isinstance(node, ast.Assign)
        and any(isinstance(target, ast.Name) and target.id == "NATIVE_ENGINE_PATCHES"
                for target in node.targets)
    ]
    if len(assignments) != 1:
        raise RuntimeError("Missing or ambiguous native engine patch list")
    prefix = "void GPU::PrepareAmbientCaptureBankRemap("
    suffix = "\n\nvoid GPU::CheckCaptureStart()"
    hooks = [new.split(suffix, 1)[0] for path, _, new in assignments[0]
             if path == "src/GPU.cpp" and new.startswith(prefix) and suffix in new]
    if len(hooks) != 1:
        raise RuntimeError("Missing or ambiguous remap hook")
    sync_all = [new for path, _, new in assignments[0]
                if path == "src/GPU.cpp" and new.startswith("void GPU::SyncAllVRAMCaptures()")]
    if len(sync_all) != 1:
        raise RuntimeError("Missing or ambiguous full capture sync hook")
    with tempfile.TemporaryDirectory(prefix="ambient-capture-remap-") as work:
        work = Path(work)
        (work / "ambient_capture_remap_hook.inc").write_text(hooks[0] + "\n")
        executable = work / "capture-remap-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_ds_remap_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)
        (work / "ambient_capture_sync_all_hook.inc").write_text(sync_all[0])
        executable = work / "capture-sync-all-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_ds_sync_all_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Compile the actual ring abort method against deterministic
        # wait/discard failures; a real GPU fixture cannot reliably
        # inject driver device loss at these exact boundaries.
        ring = (HERE / "ambient_vulkan_retro_ring.h").read_text()
        start = ring.index("    VkResult discard() noexcept {")
        end = ring.index("    // Call while the frontend Vulkan context", start)
        (work / "ambient_frame_discard_hook.inc").write_text(ring[start:end])
        start = ring.index("    VkResult tryReset() noexcept {", end)
        end = ring.index("private:", start)
        (work / "ambient_ring_reset_hook.inc").write_text(ring[start:end])
        start = ring.index("        if(mask_!=mask){")
        end = ring.index("        interface_->wait_sync_index", start)
        (work / "ambient_ring_mask_hook.inc").write_text(ring[start:end])
        start = ring.index("        if(slot){\n            slot->frontendLease=false;")
        end = ring.index("        if(slot&&(slot->image.extent().width", start)
        (work / "ambient_ring_acquire_hook.inc").write_text(ring[start:end])
        start = end
        end = ring.index("        if(!slot){", start)
        (work / "ambient_ring_resize_hook.inc").write_text(ring[start:end])
        start = end
        end = ring.index("        const auto r=noteResult(health_->run([&]{return slot->frame.begin(", start)
        (work / "ambient_ring_new_slot_hook.inc").write_text(ring[start:end])
        start = ring.index("    VkDeviceSize remainingAllocation(")
        end = ring.index("    VkResult submit() noexcept", start)
        (work / "ambient_ring_allocation_hook.inc").write_text(ring[start:end])
        engine = (HERE / "ambient_melonds_renderer.h").read_text()
        start = engine.index("    VkResult idle() const noexcept {")
        end = engine.index("    VkResult submit(NativeFrameSlot", start)
        (work / "ambient_emulator_queue_idle_hook.inc").write_text(engine[start:end])
        executable = work / "frame-discard-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_frame_discard_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Compile production copy/output methods with deterministic loss
        # injection at each command boundary, independent of GPU hardware.
        color = (HERE / "ambient_vulkan_color_layers.h").read_text()
        start = color.index("    bool copyRows(")
        end = color.index("    // Buffer must", start)
        (work / "ambient_color_copy_hook.inc").write_text(color[start:end])
        start = ring.index("    bool beginOutput(")
        end = ring.index("    // Required only", start)
        (work / "ambient_output_record_hook.inc").write_text(ring[start:end])
        executable = work / "color-output-record-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_color_output_record_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)

        # Test the production requirements-only path, including driver
        # failure output parameters, memory type checks and combined overflow.
        targets = (HERE / "ambient_vulkan_target.h").read_text()
        uploads = (HERE / "ambient_vulkan_texture_cache.h").read_text()
        frames = (HERE / "ambient_vulkan_frame_slot.h").read_text()
        for production, prefix, suffix, name in (
            (targets, "template<class Handle,class Create>", "inline bool memoryType", "frame_requirement_handle.inc"),
            (targets, "    static VkResult probeAllocation(", "    const VkImageViewCreateInfo& createInfo()", "frame_image_initialize_hook.inc"),
            (targets, "    VkResult initialize(VkDevice device, VkExtent2D extent,", "    VkRenderPass pass()", "frame_target_initialize_hook.inc"),
            (uploads, "    static VkBufferCreateInfo bufferInfo(", "    friend class NativeFrameSlot;", "frame_requirement_buffer_info.inc"),
            (uploads, "    static VkResult probeAllocation(", "    VkResult initialize(", "frame_requirement_upload.inc"),
            (frames, "    static constexpr VkBufferUsageFlags uploadUsage_", "    enum class State", "frame_requirement_usage.inc"),
            (frames, "    static VkResult probeUpload(", "    VkResult initialize(", "frame_requirement_frame.inc"),
            (frames, "    VkResult initialize(VkPhysicalDevice", "    VkResult begin(uint64_t", "frame_initialize_hook.inc"),
            (uploads, "    VkResult initialize(VkPhysicalDevice", "    VkResult begin() noexcept", "frame_upload_initialize_hook.inc"),
            (ring, "        static constexpr VkImageUsageFlags outputUsage", "        VkResult initialize(", "frame_requirement_slot.inc"),
        ):
            start = production.index(prefix)
            end = production.index(suffix, start)
            (work / name).write_text(production[start:end])
        executable = work / "frame-requirement-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_frame_requirement_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        executable = work / "frame-initialize-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_frame_initialize_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        executable = work / "frame-output-initialize-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_frame_output_initialize_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Exercise the actual mapped upload methods on a mock driver.
        start = uploads.index("class TextureUploadArena {")
        end = uploads.index("// Direct adapter", start)
        (work / "render_upload_arena.inc").write_text(uploads[start:end])
        executable = work / "upload-health-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_upload_health_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)

        # Compile the complete production descriptor and texture pools
        # against a deterministic driver with asynchronous loss injection.
        descriptors = (HERE / "ambient_vulkan_descriptors.h").read_text()
        start = descriptors.index("class DescriptorArena {")
        end = descriptors.index("} // namespace", start)
        (work / "render_descriptor_arena.inc").write_text(descriptors[start:end])
        start = descriptors.index("    struct Binding {")
        end = descriptors.index("    // Fence must identify", start)
        (work / "ambient_descriptor_batch_hook.inc").write_text(descriptors[start:end])
        executable = work / "descriptor-batch-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_descriptor_batch_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)
        start = uploads.index("class TextureArrayPool {")
        end = uploads.index("// Matches Texcache", start)
        (work / "render_texture_pool.inc").write_text(uploads[start:end])
        executable = work / "render-health-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_render_health_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Extract actual emulator lifecycle methods for terminal-device tests.
        for prefix, suffix, name in (
            ("    ~EmulatorRenderer() override", "    bool Init() override", "ambient_renderer_destructor_hook.inc"),
            ("    void Reset() override", "    // Called after the engine has synchronized", "ambient_renderer_reset_hook.inc"),
            ("    bool PrepareRendererRelease(", "    // Checked ownership changes", "ambient_renderer_prepare_release_hook.inc"),
            ("    void SetRenderSettings(", "    bool beginFrame(", "ambient_renderer_settings_hook.inc"),
        ):
            start = engine.index(prefix)
            end = engine.index(suffix, start)
            (work / name).write_text(engine[start:end])
        start = engine.index("            // Preserve the actual Vulkan result from a failed child")
        end = engine.index("\n        }\n", start) + 1
        (work / "ambient_renderer_child_init_hook.inc").write_text(engine[start:end])
        executable = work / "renderer-lifecycle-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_renderer_lifecycle_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Extract child lifecycle and abort paths from the actual production
        # headers so the failure-injection test cannot drift from the renderer.
        child2d = (HERE / "ambient_melonds_renderer2d.h").read_text()
        child3d = (HERE / "ambient_melonds_renderer3d.h").read_text()
        child_slot = (HERE / "ambient_vulkan_frame_slot.h").read_text()
        child_textures = (HERE / "ambient_vulkan_texture_cache.h").read_text()
        for source, prefix, suffix, name in (
            (child2d, "    void Reset() override", "    bool bindFrame", "child_2d_reset.inc"),
            (child2d, "    void VBlank() override", "private:", "child_2d_flush.inc"),
            (child2d, "    VkResult recordingStatus() const noexcept", "    bool admit(", "child_2d_admission.inc"),
            (child_slot, "    VkResult recordingStatus() const noexcept", "    bool submissionAccepted()", "slot_recording_admission.inc"),
            (engine, "    bool active() noexcept", "    bool checkChildren()", "parent_recording_admission.inc"),
            (child_textures, "    using Rollover=VkResult(*)(void*) noexcept;", "    VkResult status() const noexcept", "texture_admission_lifecycle.inc"),
            (child_textures, "    bool admitRecording() noexcept", "    VkPhysicalDevice physical_=", "texture_admission_gate.inc"),
            (child3d, "    void Reset() override", "    bool bindFrame", "child_3d_reset.inc"),
            (engine, "    bool checkChildren() noexcept", "    void fail(", "child_check_children.inc"),
            (engine, "    void abortFrame(", "    void unbindFrame()", "child_abort.inc"),
        ):
            start = source.index(prefix)
            end = source.index(suffix, start)
            (work / name).write_text(source[start:end])
        executable = work / "child-failure-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_child_failure_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Compile the actual engine ownership transfer and wrapper release
        # together so failed retirement cannot silently drop either owner.
        replace_hooks = [new for path, _, new in assignments[0]
                         if path == "src/GPU.cpp" and "bool GPU::TrySetRenderer(" in new]
        if len(replace_hooks) != 1:
            raise RuntimeError("Missing or ambiguous checked renderer replacement")
        replace_source = replace_hooks[0]
        start = replace_source.index("bool GPU::TrySetRenderer(")
        end = replace_source.index("void GPU::InstallAmbientRenderer(", start)
        (work / "ambient_engine_try_replace_hook.inc").write_text(replace_source[start:end])
        wrapper = (HERE / "ambient_libretro_vulkan_state.h").read_text()
        start = wrapper.index("    bool TryReleaseEngine(")
        end = wrapper.index("    // Called after the engine renderer has been replaced", start)
        (work / "ambient_wrapper_try_release_hook.inc").write_text(wrapper[start:end])
        executable = work / "renderer-replacement-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_renderer_replacement_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Exercise the production idle-loss predicate and recovery method.
        wrapper_patches = [
            ast.literal_eval(node.value)
            for node in source.body
            if isinstance(node, ast.Assign)
            and any(isinstance(target, ast.Name) and target.id == "PATCHES"
                    for target in node.targets)
        ]
        if len(wrapper_patches) != 1:
            raise RuntimeError("Missing or ambiguous native wrapper patch list")
        fallback_hooks = [new.split("void MelonDsDs::RenderStateWrapper::Apply", 1)[0]
                          for path, _, new in wrapper_patches[0]
                          if path == "render/render.cpp"
                          and new.startswith("bool MelonDsDs::RenderStateWrapper::SoftwareFallbackRequested()")]
        if len(fallback_hooks) != 1:
            raise RuntimeError("Missing or ambiguous wrapper fallback predicate")
        (work / "ambient_wrapper_fallback_requested_hook.inc").write_text(fallback_hooks[0])
        for production, prefix, suffix, name in (
            (wrapper, "    bool Failed() const noexcept", "    bool ContextReset(", "ambient_wrapper_failed_hook.inc"),
            (engine, "    void recoverSubmittedCaptures()", "    bool pendingCaptureLines", "ambient_capture_recovery_hook.inc"),
            (engine, "    VkResult flushCaptureThrough(", "    VkResult recordCapture(", "ambient_capture_flush_hook.inc"),
            (engine, "    VkResult flushDisplayThrough(", "    VkResult updateAux()", "ambient_display_flush_hook.inc"),
        ):
            start = production.index(prefix)
            end = production.index(suffix, start)
            (work / name).write_text(production[start:end])
        executable = work / "renderer-recovery-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_renderer_recovery_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Extract the actual capture-transfer and accepted-write methods.
        for prefix, suffix, name in (
            ("    bool PrepareCaptureTransfer(", "    void PreSavestate()", "ambient_capture_transfer_hook.inc"),
            ("    void captureSubmissionAccepted()", "    // A discarded command buffer", "ambient_capture_accepted_hook.inc"),
        ):
            start = engine.index(prefix)
            end = engine.index(suffix, start)
            (work / name).write_text(engine[start:end])
        start = wrapper.index("    void PublishFrame(melonDS::NDS&")
        end = wrapper.index("    void Abort(melonDS::NDS&", start)
        (work / "ambient_wrapper_publish_hook.inc").write_text(wrapper[start:end])
        start = end
        end = wrapper.index("    // Ordinary settings changes", start)
        (work / "ambient_wrapper_abort_hook.inc").write_text(wrapper[start:end])
        executable = work / "capture-transfer-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_capture_transfer_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Exercise the actual save-state preflight and wrapper patch
        # statements without a Vulkan driver or a full upstream build.
        start = engine.index("    bool PrepareAmbientSavestate(")
        end = engine.index("    // Stop can happen", start)
        (work / "ambient_savestate_preflight_hook.inc").write_text(engine[start:end])
        for old_anchor, name in (
            ("            melonDS::Savestate state;\n            Console->DoSavestate(&state);", "ambient_savestate_size_hook.inc"),
            ("    if (_savestateSize) {\n        // If we know how big", "ambient_savestate_save_hook.inc"),
            ("    melonDS::Savestate state;\n    Console->DoSavestate(&state);", "ambient_savestate_uncached_hook.inc"),
            ("        _savestateSize = SerializeSize();", "ambient_savestate_load_size_hook.inc"),
            ("    if (!(Console->DoSavestate(&savestate)", "ambient_savestate_load_hook.inc"),
            ("        return Console->DoSavestate(&state) && !state.Error;", "ambient_savestate_cached_hook.inc"),
        ):
            hooks = [new for path, old, new in wrapper_patches[0]
                     if path == "core/core.cpp" and old.startswith(old_anchor)]
            if len(hooks) != 1:
                raise RuntimeError(f"Missing or ambiguous save-state hook: {name}")
            (work / name).write_text(hooks[0] + "\n")
        for prefix, name in (
            ("bool MelonDsDs::CoreState::Serialize(", "ambient_savestate_save_entry.inc"),
            ("bool MelonDsDs::CoreState::Unserialize(", "ambient_savestate_load_entry.inc"),
        ):
            hooks = [new for path, old, new in wrapper_patches[0]
                     if path == "core/core.cpp" and old.startswith(prefix)]
            if len(hooks) != 1:
                raise RuntimeError(f"Missing or ambiguous save-state entry: {name}")
            (work / name).write_text(hooks[0].split("ZoneScopedN(TracyFunction);\n", 1)[1] + "\n")
        executable = work / "savestate-preflight-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_savestate_preflight_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Verify the exact frame-retirement and upload-fence admission
        # methods with deterministic driver outcomes, including timeouts.
        slot = (HERE / "ambient_vulkan_frame_slot.h").read_text()
        uploads = (HERE / "ambient_vulkan_texture_cache.h").read_text()
        for source, prefix, suffix, name in (
            (slot, "    VkResult begin(uint64_t", "    VkCommandBuffer command()", "ambient_frame_begin_hook.inc"),
            (slot, "    void noteDeviceIdle()", "    VkResult wait(uint64_t", "ambient_frame_idle_hook.inc"),
            (slot, "    VkResult wait(uint64_t", "    // Discarding must", "ambient_frame_wait_hook.inc"),
            (slot, "    VkResult discard(VulkanQueueHealth*", "    // Queue retirement is proof", "ambient_frame_slot_discard_hook.inc"),
            (ring, "    VkResult tryReset()", "    void reset() noexcept", "ambient_ring_reset_hook.inc"),
            (slot, "    VkResult tryReset(VkResult queueRetirement", "private:", "ambient_frame_reset_hook.inc"),
            (uploads, "    VkResult beginAfterRetirement(", "    VkResult fail(", "ambient_upload_retired_hook.inc"),
        ):
            start = source.index(prefix)
            end = source.index(suffix, start)
            (work / name).write_text(source[start:end])
        executable = work / "frame-retirement-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_frame_retirement_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)


        executable = work / "ring-retirement-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_ring_retirement_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Compile production submission gates, not parallel copies of the policy.
        for production, prefix, suffix, name in (
            (slot, "    VkResult submit(VkQueue", "    // Only the frontend's explicit device-idle guarantee", "ambient_frame_submit_hook.inc"),
            (engine, "    template<class Operation> VkResult run(", "    VkResult idle()", "ambient_queue_run_hook.inc"),
            (engine, "    VkResult retireRecording()", "    int resolveAuxCapture", "ambient_partial_engine_hook.inc"),
            (ring, "    VkResult submitPartial()", "    VkResult discard()", "ambient_partial_ring_hook.inc"),
        ):
            start = production.index(prefix)
            end = production.index(suffix, start)
            (work / name).write_text(production[start:end])
        for test in ("ambient_frame_submit_test.cpp", "ambient_partial_submission_test.cpp"):
            executable = work / Path(test).stem
            subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                            "-Wall", "-Wextra", "-Werror", "-I", str(work),
                            str(HERE / test), "-o", str(executable)], check=True)
            subprocess.run([str(executable)], check=True)


        # Compare actual cached Vulkan command recording with the original
        # full binding path, including equivalent effective index offsets.
        raster = (HERE / "ambient_vulkan_raster.h").read_text()
        start = raster.index("    bool record(VkCommandBuffer cmd,")
        end = raster.index("    VkPipelineLayout layout()", start)
        (work / "ambient_raster_record_hook.inc").write_text(raster[start:end])
        executable = work / "raster-record-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_raster_record_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)


        # Compile the exact production background batch method and target
        # extent mapping against deterministic resource/recording failures.
        targets = (HERE / "ambient_vulkan_2d_targets.h").read_text()
        for prefix, suffix, name in (
            ("    VkResult recordBackgrounds(", "    VkResult recordSpritePre(", "ambient_background_batch_hook.inc"),
            ("    static VkExtent2D backgroundExtent(", "    template<class T>", "ambient_background_extent_hook.inc"),
        ):
            start = targets.index(prefix)
            end = targets.index(suffix, start)
            (work / name).write_text(targets[start:end])
        executable = work / "2d-batch-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_2d_batch_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Execute the actual negotiation method with deterministic Vulkan ABI stubs.
        negotiation = (HERE / "ambient_vulkan_retro_negotiation.h").read_text()
        start = negotiation.index("    static bool create(")
        end = negotiation.index("    static retro_hw_render_context_negotiation_interface_vulkan& interface()", start)
        (work / "ambient_negotiation_hook.inc").write_text(negotiation[start:end])
        start = negotiation.index("    struct Identity {")
        end = negotiation.index("\n};", start)
        (work / "ambient_negotiation_identity.inc").write_text(negotiation[start:end] + "\n")
        executable = work / "negotiation-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_negotiation_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)

        # Execute full renderer initialization and readback admission with
        # deterministic driver failures before any live emulator is required.
        for prefix, suffix, name in (
            ("    bool Init() override", "    void Reset() override", "ambient_renderer_init_hook.inc"),
            ("    VkResult initializeReadback()", "    void release(", "ambient_renderer_readback_init_hook.inc"),
        ):
            start = engine.index(prefix)
            end = engine.index(suffix, start)
            (work / name).write_text(engine[start:end])
        executable = work / "renderer-initialization-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_renderer_initialization_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)

        # Exercise the actual wrapper admission and renderer replacement.
        start = wrapper.index("    bool ContextReset(")
        end = wrapper.index("    bool BeginFrame(", start)
        (work / "ambient_context_admission_hook.inc").write_text(wrapper[start:end])
        executable = work / "context-admission-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_context_admission_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)


        # Verify the exact sparse image transfer and auxiliary conversion
        # methods without relying on a Vulkan driver for fault injection.
        inputs = (HERE / "ambient_vulkan_2d_inputs.h").read_text()
        aux = (HERE / "ambient_vulkan_aux_inputs.h").read_text()
        vram = (HERE / "ambient_ds_vram.h").read_text()
        for production, prefix, suffix, name in (
            (inputs, "    struct RowUpload {", "    void invalidateRecording()", "ambient_input_row_batch_hook.inc"),
            (aux, "    VkResult updateDirtyRows(", "    void reset()", "ambient_aux_dirty_batch_hook.inc"),
            (inputs, "    // The caller supplies a full-addressed snapshot", "    void invalidateRecording()", "ambient_palette_batch_hook.inc"),
            (vram, "template<unsigned ExtendedRows>\nclass PaletteUploadPlan", "constexpr uint16_t dsR5G5B5A1", "ambient_palette_plan_hook.inc"),
            (vram, "constexpr uint16_t dsR5G5B5A1", "inline std::array<int8_t,256*16> dsMosaicTable", "ambient_palette_pack_hook.inc"),
            (vram, "template<class Word,class Emit>\nbool dirtyVramRows(", "// Each extended palette", "ambient_dirty_vram_rows_hook.inc"),
            (inputs, "    template<class Word>\n    VkResult updateVram(", "    VkResult updatePalette(", "ambient_update_vram_batch_hook.inc"),
        ):
            start = production.index(prefix)
            end = production.index(suffix, start)
            (work / name).write_text(production[start:end])
        executable = work / "input-row-batch-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_input_row_batch_test.cpp"), "-o", str(executable)],
                       check=True)
        subprocess.run([str(executable)], check=True)

        # Exercise the actual presentation and shader initialization gates.
        presentation = (HERE / "ambient_vulkan_presentation.h").read_text()
        scene = (HERE / "ambient_vulkan_scene.h").read_text()
        final = (HERE / "ambient_vulkan_scene_final.h").read_text()
        scene_target = (HERE / "ambient_vulkan_3d_target.h").read_text()
        for source, prefix, suffix, name in (
            (scene, "    VkResult initialize(", "    const RasterProgram& polygonProgram", "ambient_scene_init_hook.inc"),
            (final, "    VkResult initialize(", "    static RasterState edgeState", "ambient_scene_final_init_hook.inc"),
            (scene_target, "    VkResult initialize(", "    const RasterImage& color()", "ambient_3d_target_init_hook.inc"),
            (child3d, "    bool Init() override", "    // Reset may be called", "ambient_3d_renderer_init_hook.inc"),
            (presentation, "    VkResult initialize(", "    void reset()", "ambient_presentation_hook.inc"),
            (raster, "    VkResult initialize(", "    VkResult createPipeline(", "ambient_raster_init_hook.inc"),
            (raster, "        VkPipeline pipeline = VK_NULL_HANDLE;", "    // Record a DS draw", "ambient_raster_pipeline_tail.inc"),
        ):
            start = source.index(prefix)
            end = source.index(suffix, start)
            (work / name).write_text(source[start:end])
        executable = work / "presentation-health-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_presentation_health_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)

        # Compile the actual nested initialization and cached pipeline gates.
        for filename, prefix, suffix, name in (
            ("ambient_vulkan_color_layers.h", "    VkResult initialize(", "    bool beginDisplay(", "layers.inc"),
            ("ambient_vulkan_2d.h", "    VkResult initialize(", "    const RasterProgram& program()", "draw.inc"),
            ("ambient_vulkan_capture_targets.h", "    VkResult initialize(", "    VkDeviceSize allocationBytes()", "capture.inc"),
            ("ambient_vulkan_display_target.h", "    VkResult initialize(", "    VkImageView view()", "display.inc"),
            ("ambient_vulkan_2d_inputs.h", "    VkResult initialize(VkPhysicalDevice physical,VkDevice device,unsigned engine", "    VkImageView bgVram()", "inputs.inc"),
            ("ambient_vulkan_aux_inputs.h", "    VkResult initialize(", "    VkImageView view()", "aux.inc"),
            ("ambient_vulkan_scene.h", "    VkResult getPipeline(", "    VkDevice device_", "pipeline.inc"),
        ):
            source = (HERE / filename).read_text()
            start = source.index(prefix)
            end = source.index(suffix, start)
            (work / name).write_text(source[start:end])
        executable = work / "resource-tree-test"
        subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                        "-Wall", "-Wextra", "-Werror", "-I", str(work),
                        str(HERE / "ambient_resource_tree_test.cpp"), "-o", str(executable)], check=True)
        subprocess.run([str(executable)], check=True)


if __name__ == "__main__":
    main()
