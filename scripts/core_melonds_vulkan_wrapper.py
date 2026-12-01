#!/usr/bin/env python3
"""Candidate-only integration of native Vulkan with the real libretro wrapper.

The pinned source anchors fail closed on incompatible upstream changes.
No regular catalog core is modified or published by this recipe.
"""
from pathlib import Path
from core_melonds_gles import replace
from core_melonds_vulkan import translate_wrapper_screen

PATCHES = [
    [
        "config/types.hpp",
        "        Compute = 2,",
        "        Compute = 2,\n        Vulkan = 3,"
    ],
    [
        "config/types.hpp",
        "return mode != RenderMode::Software;",
        "return mode == RenderMode::OpenGl || mode == RenderMode::Compute;"
    ],
    [
        "config/parse.hpp",
        "        if (value == config::values::COMPUTE) return MelonDsDs::RenderMode::Compute;",
        "        if (value == config::values::COMPUTE) return MelonDsDs::RenderMode::Compute;\n        if (value == \"vulkan\") return MelonDsDs::RenderMode::Vulkan;"
    ],
    [
        "config/definitions/video.hpp",
        "            {MelonDsDs::config::values::OPENGL, \"OpenGL (Classic)\"},",
        "            {MelonDsDs::config::values::OPENGL, \"OpenGL (Classic)\"},\n            {\"vulkan\", \"Vulkan (Experimental)\"},"
    ],
    [
        "config/visibility.cpp",
        "ShowOpenGlOptions = !renderer || UsesOpenGl(*renderer);",
        "ShowOpenGlOptions = !renderer || UsesOpenGl(*renderer) || *renderer == RenderMode::Vulkan;"
    ],
    [
        "config/visibility.cpp",
        "ShowLegacyOpenGlOptions = !renderer || *renderer == RenderMode::OpenGl;",
        "ShowLegacyOpenGlOptions = !renderer || *renderer == RenderMode::OpenGl || *renderer == RenderMode::Vulkan;"
    ],
    [
        "format.cpp",
        "        case MelonDsDs::RenderMode::Compute:",
        "        case MelonDsDs::RenderMode::Vulkan:\n            name = \"Vulkan (Experimental)\";\n            break;\n        case MelonDsDs::RenderMode::Compute:"
    ],
    [
        "render/render.hpp",
        "        bool Ready() const noexcept { return _renderState && _renderState->Ready(); }",
        "        bool Ready() const noexcept { return _renderState && _renderState->Ready(); }\n        bool BeginFrame(melonDS::NDS& nds, const ScreenLayoutData& layout) noexcept;"
    ],
    [
        "render/render.cpp",
        "#include \"render/software.hpp\"",
        "#include \"render/software.hpp\"\n#include <ambient_vulkan_candidate/ambient_libretro_vulkan_state.h>"
    ],
    [
        "render/render.cpp",
        "        _renderState->Render(nds, input, config, screenLayout);",
        "        _renderState->Render(nds, input, config, screenLayout);\n        if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get()); vk && vk->Failed())\n            RequestSoftwareFallback(\"Experimental Vulkan rendering failed; using software.\");"
    ],
    [
        "render/render.cpp",
        "static void ReleaseOpenGlRenderer(melonDS::NDS* nds) noexcept {",
        "bool MelonDsDs::RenderStateWrapper::BeginFrame(melonDS::NDS& nds, const ScreenLayoutData& layout) noexcept {\n    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get())) {\n        if (!vk->BeginFrame(nds, layout)) {\n            RequestSoftwareFallback(\"Experimental Vulkan frame initialization failed; using software.\");\n            return false;\n        }\n    }\n    return true;\n}\n\nstatic void ReleaseOpenGlRenderer(melonDS::NDS* nds) noexcept {\n    if (nds && dynamic_cast<ambient::melonds::vk::EmulatorRenderer*>(&nds->GetRenderer())) {\n        if (!nds->GPU.TrySetRenderer(std::make_unique<melonDS::SoftRenderer>(*nds), true)) std::abort();\n        return;\n    }"
    ],
    [
        "render/render.cpp",
        "void MelonDsDs::RenderStateWrapper::ReplaceRenderState(std::unique_ptr<RenderState> state) noexcept {",
        "void MelonDsDs::RenderStateWrapper::ReplaceRenderState(std::unique_ptr<RenderState> state) noexcept {\n    if (dynamic_cast<VulkanRenderState*>(_renderState.get()) || dynamic_cast<VulkanRenderState*>(state.get()))\n        _contextChanged = true;"
    ],
    [
        "render/render.cpp",
        "    switch (wanted) {",
        "    switch (wanted) {\n        case RenderMode::Vulkan: {\n            if (dynamic_cast<VulkanRenderState*>(_renderState.get())) break;\n            ReleaseOpenGlRenderer(nds);\n            ReplaceRenderState(nullptr);\n            if (auto vk = VulkanRenderState::New()) {\n                ReplaceRenderState(std::move(vk));\n                break;\n            }\n            retro::set_warn_message(\"Vulkan negotiation unavailable; using software rendering.\");\n            wanted = RenderMode::Software;\n            ReplaceRenderState(std::make_unique<SoftwareRenderState>(config));\n            break;\n        }"
    ],
    [
        "render/render.cpp",
        "    assert(_renderState != nullptr);",
        "    assert(_renderState != nullptr);\n    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get())) {\n        if (!vk->Update(nds, config)) RequestSoftwareFallback(\"Vulkan renderer initialization failed; using software.\");\n        return;\n    }"
    ],
    [
        "render/render.cpp",
        "void MelonDsDs::RenderStateWrapper::ContextReset(melonDS::NDS& nds, const CoreConfig& config) {",
        "void MelonDsDs::RenderStateWrapper::ContextReset(melonDS::NDS& nds, const CoreConfig& config) {\n    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get())) {\n        vk->Abort(nds);\n        // A forced frontend callback cannot leave live children of its old context.\n        if (!vk->ForceRelease(&nds)) std::abort();\n        if (!vk->ContextReset(nds, config)) RequestSoftwareFallback(\"Vulkan context negotiation failed; using software.\");\n        return;\n    }"
    ],
    [
        "render/render.cpp",
        "void MelonDsDs::RenderStateWrapper::ContextDestroyed(melonDS::NDS* nds) {",
        "void MelonDsDs::RenderStateWrapper::ContextDestroyed(melonDS::NDS* nds) {\n    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get())) {\n        if (nds) vk->Abort(*nds);\n        if (!vk->ForceRelease(nds)) std::abort();\n        return;\n    }"
    ],
    [
        "render/render.cpp",
        "std::optional<MelonDsDs::RenderMode> MelonDsDs::RenderStateWrapper::GetRenderMode() const noexcept {",
        "std::optional<MelonDsDs::RenderMode> MelonDsDs::RenderStateWrapper::GetRenderMode() const noexcept {\n    if (dynamic_cast<VulkanRenderState*>(_renderState.get())) return RenderMode::Vulkan;"
    ],
    [
        "core/core.cpp",
        "                nds.RunFrame();",
        "                if (!_renderState.BeginFrame(nds, _screenLayout)) return;\n                nds.RunFrame();"
    ],
    [
        "core/core.cpp",
        "mode && UsesOpenGl(*mode)",
        "mode && (UsesOpenGl(*mode) || *mode == RenderMode::Vulkan)"
    ],
    [
        "render/render.hpp",
        "        bool _computeUnsupported = false;",
        "        bool _computeUnsupported = false;\n        bool _vulkanUnsupported = false;"
    ],
    [
        "render/render.cpp",
        "    _fallbackMessage = std::move(message);\n    _softwareFallbackRequested = true;",
        "    _fallbackMessage = std::move(message);\n    _softwareFallbackRequested = true;\n    if (dynamic_cast<VulkanRenderState*>(_renderState.get())) _vulkanUnsupported = true;"
    ],
    [
        "render/render.cpp",
        "    RenderMode wanted = config.ConfiguredRenderer();",
        "    RenderMode wanted = config.ConfiguredRenderer();\n    if (wanted == RenderMode::Vulkan && _vulkanUnsupported) wanted = RenderMode::Software;"
    ],
    [
        "render/render.cpp",
        "            retro::set_warn_message(\"Vulkan negotiation unavailable; using software rendering.\");",
        "            _vulkanUnsupported = true;\n            retro::set_warn_message(\"Vulkan negotiation unavailable; using software rendering.\");"
    ],
    [
        "render/render.cpp",
        "    if (wanted == RenderMode::Vulkan && _vulkanUnsupported) wanted = RenderMode::Software;",
        "    if (wanted == RenderMode::Vulkan && _vulkanUnsupported) wanted = RenderMode::Software;\n    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get()); vk && wanted != RenderMode::Vulkan) {\n        if (!vk->TryRelease(nds)) {\n            RequestSoftwareFallback(\"Vulkan resources are still in use; deferring renderer replacement.\");\n            return;\n        }\n    }"
    ],
    [
        "render/render.cpp",
        "    static_cast<SoftwareRenderState*>(_renderState.get())->Render(error, config, screenLayout);",
        "    if (auto* software = dynamic_cast<SoftwareRenderState*>(_renderState.get()))\n        software->Render(error, config, screenLayout);"
    ],
    [
        "render/render.cpp",
        "    _softwareFallbackRequested = false;\n\n    ReleaseOpenGlRenderer(nds);",
        "    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get())) {\n        if (vk->Failed() && !_softwareFallbackRequested) RequestSoftwareFallback(\"Vulkan device unavailable; using software.\");\n        if (!vk->TryRelease(nds)) {\n            _softwareFallbackRequested = true;\n            return {};\n        }\n    }\n    _softwareFallbackRequested = false;\n\n    ReleaseOpenGlRenderer(nds);"
    ],
    [
        "core/core.cpp",
        "        FallBackToSoftwareRenderer();\n    }\n\n    if (_deferredInitializationPending",
        "        FallBackToSoftwareRenderer();\n        // A failed retirement leaves the previous renderer/context owned.\n        if (_renderState.SoftwareFallbackRequested()) return;\n    }\n\n    if (_deferredInitializationPending"
    ],
    [
        "core/core.cpp",
        "    std::string message = _renderState.FallBackToSoftware(Config, Console.get());\n    _screenLayout.Apply(Config, _renderState);",
        "    std::string message = _renderState.FallBackToSoftware(Config, Console.get());\n    if (_renderState.SoftwareFallbackRequested()) return;\n    _screenLayout.Apply(Config, _renderState);"
    ],
    ["render/render.hpp","        [[nodiscard]] bool SoftwareFallbackRequested() const noexcept { return _softwareFallbackRequested; }","        [[nodiscard]] bool SoftwareFallbackRequested() const noexcept;"],
    ["render/render.cpp","void MelonDsDs::RenderStateWrapper::Apply(const CoreConfig& config, melonDS::NDS* nds) noexcept {","bool MelonDsDs::RenderStateWrapper::SoftwareFallbackRequested() const noexcept {\n    const auto* vk = dynamic_cast<const VulkanRenderState*>(_renderState.get());\n    return _softwareFallbackRequested || (vk && vk->Failed());\n}\n\nvoid MelonDsDs::RenderStateWrapper::Apply(const CoreConfig& config, melonDS::NDS* nds) noexcept {"],
    [
        "render/render.hpp",
        "        bool BeginFrame(melonDS::NDS& nds, const ScreenLayoutData& layout) noexcept;",
        "        bool BeginFrame(melonDS::NDS& nds, const ScreenLayoutData& layout) noexcept;\n        bool PrepareConsoleReplacement(melonDS::NDS& nds) noexcept;"
    ],
    [
        "render/render.cpp",
        "bool MelonDsDs::RenderStateWrapper::BeginFrame(melonDS::NDS& nds, const ScreenLayoutData& layout) noexcept {",
        "bool MelonDsDs::RenderStateWrapper::PrepareConsoleReplacement(melonDS::NDS& nds) noexcept {\n    if (auto* vk = dynamic_cast<VulkanRenderState*>(_renderState.get())) {\n        if (!vk->TryReleaseEngine(&nds, false)) {\n            if (!vk->Ready()) RequestSoftwareFallback(\"Vulkan context unavailable during console reset; using software.\");\n            return false;\n        }\n    }\n    return true;\n}\n\nbool MelonDsDs::RenderStateWrapper::BeginFrame(melonDS::NDS& nds, const ScreenLayoutData& layout) noexcept {"
    ],
    [
        "core/core.hpp",
        "        bool _deferredInitializationPending = false;",
        "        bool _deferredInitializationPending = false;\n        bool _ambientResetPending = false;"
    ],
    [
        "core/core.cpp",
        "    if (_deferredInitializationPending && !RunDeferredInitialization()) [[unlikely]] {",
        "    if (_ambientResetPending) {\n        try { Reset(); }\n        catch (const std::exception& e) { retro::set_error_message(e.what()); retro::shutdown(); return; }\n        catch (...) { retro::set_error_message(\"Deferred console reset failed.\"); retro::shutdown(); return; }\n        if (_ambientResetPending || _renderState.SoftwareFallbackRequested()) return;\n    }\n\n    if (_deferredInitializationPending && !RunDeferredInitialization()) [[unlikely]] {"
    ],
    [
        "core/core.cpp",
        "void MelonDsDs::CoreState::Reset() {\n    ZoneScopedN(TracyFunction);",
        "void MelonDsDs::CoreState::Reset() {\n    ZoneScopedN(TracyFunction);\n    _ambientResetPending = false;"
    ],
    [
        "core/core.cpp",
        "    ApplyConfig(Config);\n    _syncClock = Config.StartTimeMode() == StartTimeMode::Sync;",
        "    ApplyConfig(Config);\n    if (_renderState.SoftwareFallbackRequested() || !_renderState.PrepareConsoleReplacement(*Console)) {\n        _ambientResetPending = true;\n        return;\n    }\n    _syncClock = Config.StartTimeMode() == StartTimeMode::Sync;"
    ],
    [
        "core/core.cpp",
        "    _renderState.Apply(config, Console.get());\n    _screenLayout.Apply(config, _renderState);\n    _inputState.SetConfig(config);",
        "    _renderState.Apply(config, Console.get());\n    _inputState.SetConfig(config);"
    ],
    [
        "core/core.cpp",
        "    _netState.Apply(config);\n    _screenLayout.SetDirty();",
        "    _netState.Apply(config);"
    ],
    [
        "core/core.cpp",
        "    std::optional<RenderMode> newRenderer = _renderState.GetRenderMode();",
        "    // Do not publish geometry or recreate a frontend context while the old renderer is retained.\n    if (_renderState.SoftwareFallbackRequested()) return;\n    std::optional<RenderMode> newRenderer = _renderState.GetRenderMode();"
    ],
    [
        "core/core.cpp",
        "        _renderState.UpdateRenderer(Config, *Console);\n        UpdateSystemAvInfo(oldMaxSize);",
        "        _renderState.UpdateRenderer(Config, *Console);\n        if (_renderState.SoftwareFallbackRequested()) return;\n        _screenLayout.Apply(config, _renderState);\n        UpdateSystemAvInfo(oldMaxSize);"
    ],
    [
        "core/core.cpp",
        "        // The frontend will learn about our first context and geometry from retro_get_system_av_info\n        (void)_renderState.TakeContextChange();",
        "        _screenLayout.Apply(config, _renderState);\n        _screenLayout.SetDirty();\n        // The frontend will learn about our first context and geometry from retro_get_system_av_info\n        (void)_renderState.TakeContextChange();"
    ],
    [
        "core/core.cpp",
        "        UpdateConsole(Config, nds);\n    }",
        "        UpdateConsole(Config, nds);\n        if (_renderState.SoftwareFallbackRequested()) return;\n    }"
    ],
    [
        "core/core.cpp",
        "        _renderState.Apply(Config, Console.get());\n        _screenLayout.Apply(Config, _renderState);",
        "        _renderState.Apply(Config, Console.get());\n        if (_renderState.SoftwareFallbackRequested()) return;\n        _screenLayout.Apply(Config, _renderState);"
    ],
    [
        "core/core.cpp",
        "    _renderState.Apply(Config, Console.get());\n    _screenLayout.Apply(Config, _renderState);\n    _screenLayout.Update();",
        "    _renderState.Apply(Config, Console.get());\n    if (_renderState.SoftwareFallbackRequested()) return true;\n    _screenLayout.Apply(Config, _renderState);\n    _screenLayout.Update();"
    ],
    [
        "core/core.cpp",
        "void MelonDsDs::CoreState::UnloadGame() noexcept {",
        "void MelonDsDs::CoreState::UnloadGame() noexcept {\n    _ambientResetPending = false;"
    ],
    ["core/core.cpp","            melonDS::Savestate state;\n            Console->DoSavestate(&state);\n            size_t length = state.Length();","            // Measuring the state executes a real save. Never cache a\n            // size obtained from failed capture synchronization.\n            if (!Console->GetRenderer().PrepareAmbientSavestate(true)) return 0;\n            melonDS::Savestate state;\n            if (state.Error || !Console->DoSavestate(&state) || state.Error) return 0;\n            size_t length = state.Length();"],
    ["core/core.cpp","    if (_savestateSize) {\n        // If we know how big the savestate for this game should be...","    // Reject before touching the supplied buffer or clearing GPU mappings.\n    if (!Console->GetRenderer().PrepareAmbientSavestate(true)) return false;\n    if (_savestateSize) {\n        // If we know how big the savestate for this game should be..."],
    ["core/core.cpp","    melonDS::Savestate state;\n    Console->DoSavestate(&state);\n    size_t length = state.Length();","    melonDS::Savestate state;\n    if (state.Error || !Console->DoSavestate(&state) || state.Error) return false;\n    size_t length = state.Length();"],
    ["core/core.cpp","        _savestateSize = SerializeSize();","        // A transient native capture failure must not cache zero as a\n        // permanent size or permit a zero-byte state to be loaded.\n        const auto size = SerializeSize();\n        if (!size) return false;\n        _savestateSize = size;"],
    ["core/core.cpp","    if (!(Console->DoSavestate(&savestate) && !savestate.Error))\n        return false;","    // Before changing any emulated memory, prove that the old native\n    // renderer can retire. PostSavestate consumes that proof on reset.\n    if (!Console->GetRenderer().PrepareAmbientSavestate(false)) return false;\n    if (!(Console->DoSavestate(&savestate) && !savestate.Error))\n        return false;"],
    ["core/core.cpp","#include \"core.hpp\"","#include \"core.hpp\"\n#include <ambient_vulkan_candidate/ambient_savestate_envelope.h>"],
    ["core/core.cpp","bool MelonDsDs::CoreState::Serialize(std::span<std::byte> data) const noexcept {\n    ZoneScopedN(TracyFunction);\n    if (_messageScreen)\n        return false;","bool MelonDsDs::CoreState::Serialize(std::span<std::byte> data) const noexcept {\n    ZoneScopedN(TracyFunction);\n    if (_messageScreen || !ambient::melonds::validSavestateBufferSize(data.size()) ||\n        (_savestateSize && data.size() < *_savestateSize))\n        return false;"],
    ["core/core.cpp","        return Console->DoSavestate(&state) && !state.Error;","        return !state.Error && Console->DoSavestate(&state) && !state.Error;"],
    ["core/core.cpp","bool MelonDsDs::CoreState::Unserialize(std::span<const std::byte> data) noexcept {\n    ZoneScopedN(TracyFunction);\n    if (_messageScreen)\n        return false;","bool MelonDsDs::CoreState::Unserialize(std::span<const std::byte> data) noexcept {\n    ZoneScopedN(TracyFunction);\n    // Validate the container before SerializeSize can perform a real save,\n    // or the upstream section scanner can follow a malformed length.\n    if (_messageScreen || !ambient::melonds::validSavestateEnvelope(data.data(), data.size()))\n        return false;"]
]

NATIVE_WRAPPER_SOURCES = tuple(sorted({"src/libretro/" + p[0] for p in PATCHES} |
    {"src/libretro/glsl/melondsds.vert", "src/libretro/glsl/melondsds.frag"}))


def prepare_native_wrapper(root):
    root = Path(root) / "src/libretro"
    for stage in ("vert", "frag"):
        translate_wrapper_screen(stage, (root / "glsl" / f"melondsds.{stage}").read_text())
    changes = {}
    for relative, old, new in PATCHES:
        path = root / relative
        source = changes[path] if path in changes else path.read_text()
        changes[path] = replace(source, old, new, f"Vulkan wrapper {relative}")
    for path, source in changes.items():
        path.write_text(source)


# Candidate-only engine ABI extension. This is intentionally separate from
# the GLES-only patcher so regular builds retain their original ABI.
NATIVE_ENGINE_PATCHES = [
    [
        "src/GPU.h",
        "    void SetRenderer(std::unique_ptr<Renderer>&& renderer) noexcept;",
        "    void SetRenderer(std::unique_ptr<Renderer>&& renderer) noexcept;\n    bool TrySetRenderer(std::unique_ptr<Renderer>&& renderer, bool allowLostDevice, bool allowCaptureDiscard = false, bool* discardedCapture = nullptr) noexcept;\n    void InstallAmbientRenderer(std::unique_ptr<Renderer>&& renderer) noexcept;"
    ],
    [
        "src/GPU.h",
        "    virtual void PostSavestate() {}",
        "    virtual bool PrepareRendererRelease(bool allowLostDevice) noexcept { (void)allowLostDevice; return true; }\n    virtual bool PrepareCaptureTransfer(bool allowLostDevice, bool allowCaptureDiscard, bool& discarded) noexcept { (void)allowLostDevice; (void)allowCaptureDiscard; discarded = false; return true; }\n    virtual bool PrepareAmbientSavestate(bool saving) noexcept { (void)saving; return true; }\n    virtual void PostSavestate() {}"
    ],
    [
        "src/GPU.cpp",
        "void GPU::SetRenderer(std::unique_ptr<Renderer>&& renderer) noexcept\n{\n    SyncAllVRAMCaptures();\n\n    bool good = false;",
        "void GPU::SetRenderer(std::unique_ptr<Renderer>&& renderer) noexcept\n{\n    SyncAllVRAMCaptures();\n    InstallAmbientRenderer(std::move(renderer));\n}\n\nbool GPU::TrySetRenderer(std::unique_ptr<Renderer>&& renderer, bool allowLostDevice, bool allowCaptureDiscard, bool* discardedCapture) noexcept\n{\n    if (discardedCapture) *discardedCapture = false;\n    if (!renderer) return false;\n    // Keep mappings intact until the first retirement preflight succeeds.\n    if (Rend && !Rend->PrepareRendererRelease(allowLostDevice)) return false;\n    // Recover all native captures while the complete owner map is still intact.\n    // Legacy renderers retain their original SyncAll callbacks below.\n    bool discarded = false;\n    if (Rend && !Rend->PrepareCaptureTransfer(allowLostDevice, allowCaptureDiscard, discarded)) return false;\n    // Preserve ownership metadata until the second retirement gate commits.\n    // Any already restored CPU rows remain valid across a retry.\n    u16 previousCaptureFlags[16];\n    for (u32 b = 0; b < 16; ++b) previousCaptureFlags[b] = VRAMCaptureBlockFlags[b];\n    SyncAllVRAMCaptures();\n    // A standalone capture readback can submit after the first preflight.\n    if (Rend && !Rend->PrepareRendererRelease(allowLostDevice))\n    {\n        for (u32 b = 0; b < 16; ++b) VRAMCaptureBlockFlags[b] = previousCaptureFlags[b];\n        return false;\n    }\n    InstallAmbientRenderer(std::move(renderer));\n    if (discardedCapture) *discardedCapture = discarded;\n    return true;\n}\n\nvoid GPU::InstallAmbientRenderer(std::unique_ptr<Renderer>&& renderer) noexcept\n{\n    bool good = false;"
    ],
    [
        "src/GPU.h",
        "    virtual void PostSavestate() {}",
        "    virtual void PostSavestate() {}\n    // Preserve existing renderer hooks; native renderers can distinguish save and load.\n    virtual void PostSavestate(bool saving) { (void)saving; PostSavestate(); }"
    ],
    [
        "src/GPU.cpp",
        "    Rend->PostSavestate();",
        "    Rend->PostSavestate(file->Saving);"
    ],
    [
        "src/GPU.h",
        "    virtual void AllocCapture(u32 bank, u32 start, u32 len) = 0;",
        "    virtual void AllocCapture(u32 bank, u32 start, u32 len) = 0;\n    virtual void AllocCapture(u32 bank, u32 start, u32 len, bool preserve) {\n        (void)preserve; AllocCapture(bank, start, len);\n    }"
    ],
    [
        "src/GPU.cpp",
        "    // mark involved VRAM blocks as being a new capture\n",
        "    const u16 previous = cbflags[dstoff];\n    const bool preserve = (previous & CBFlag_IsCapture) && (previous & 3) == dstoff && ((previous >> 6) & 3) == size;\n\n    // mark involved VRAM blocks as being a new capture\n"
    ],
    [
        "src/GPU.cpp",
        "    Rend->AllocCapture(dstbank, dstoff, size);",
        "    Rend->AllocCapture(dstbank, dstoff, size, preserve);"
    ],
    [
        "src/GPU.h",
        "    virtual void SyncVRAMCapture(u32 bank, u32 start, u32 len, bool complete) = 0;",
        "    virtual void SyncVRAMCapture(u32 bank, u32 start, u32 len, bool complete) = 0;\n    virtual bool CaptureSyncPending(u32 bank, u32 start, u32 len) const noexcept {\n        (void)bank; (void)start; (void)len; return false;\n    }\n    virtual void InvalidateCapture(u32 bank, u32 start, u32 len) noexcept {\n        (void)bank; (void)start; (void)len;\n    }\n    virtual void RetireCapture(u32 bank, u32 start, u32 len) noexcept {\n        (void)bank; (void)start; (void)len;\n    }\n    virtual bool PrepareCaptureBankRemap(u32 bank) noexcept { (void)bank; return false; }\n    virtual bool CaptureFullyCovered(u32 bank, u32 start, u32 len) const noexcept {\n        (void)bank; (void)start; (void)len; return true;\n    }\n    virtual bool AmbientCaptureMetadata() const noexcept { return false; }\n    virtual void SyncAmbientCaptureBank(u32 bank) noexcept { (void)bank; }"
    ],
    [
        "src/GPU.cpp",
        "    if (flags & CBFlag_Synced)\n    {\n        if (write)",
        "    if ((flags & CBFlag_Synced) && !Rend->CaptureSyncPending(bank, start, len))\n    {\n        if (write)"
    ],
    [
        "src/GPU.cpp",
        "        if (write)\n            VRAMCBFlagsClear(bank, start);\n        return;",
        "        if (write)\n        {\n            Rend->InvalidateCapture(bank, start, len);\n            VRAMCBFlagsClear(bank, start);\n        }\n        return;"
    ],
    [
        "src/GPU.cpp",
        "        // the renderer will need to use the emulated VRAM contents\n        VRAMCBFlagsClear(bank, start);",
        "        // the renderer will need to use the emulated VRAM contents\n        Rend->InvalidateCapture(bank, start, len);\n        VRAMCBFlagsClear(bank, start);"
    ],
    [
        "src/GPU.h",
        "    int GetCaptureBlock_LCDC(u32 offset);",
        "    int GetCaptureBlock_LCDC(u32 offset);\n    // Native renderer flushes the old scanline chunk before remapping.\n    void RefreshAmbientCaptureMapping() { CheckCaptureStart(); }"
    ],
    [
        "src/GPU.cpp",
        "        Rend->SyncVRAMCapture(dstbank, oldstart, oldsize, (oldflags & CBFlag_Complete));\n        VRAMCBFlagsClear(dstbank, oldstart);",
        "        Rend->SyncVRAMCapture(dstbank, oldstart, oldsize, (oldflags & CBFlag_Complete));\n        Rend->RetireCapture(dstbank, oldstart, oldsize);\n        VRAMCBFlagsClear(dstbank, oldstart);"
    ],
    [
        "src/GPU.h",
        "    void CheckCaptureStart();",
        "    void PrepareAmbientCaptureBankRemap(u32 bank, bool cpuOnly) noexcept;\n    void CheckCaptureStart();"
    ],
    [
        "src/GPU.cpp",
        "void GPU::MapVRAM_AB(u32 bank, u8 cnt) noexcept\n{\n    cnt &= 0x9B;\n\n    u8 oldcnt = VRAMCNT[bank];\n    VRAMCNT[bank] = cnt;",
        "void GPU::MapVRAM_AB(u32 bank, u8 cnt) noexcept\n{\n    cnt &= 0x9B;\n\n    u8 oldcnt = VRAMCNT[bank];\n    if (oldcnt != cnt && (oldcnt & 0x83) == 0x80 && (cnt & 0x83) != 0x80)\n        PrepareAmbientCaptureBankRemap(bank, false);\n    VRAMCNT[bank] = cnt;"
    ],
    [
        "src/GPU.cpp",
        "void GPU::MapVRAM_CD(u32 bank, u8 cnt) noexcept\n{\n    cnt &= 0x9F;\n\n    u8 oldcnt = VRAMCNT[bank];\n    VRAMCNT[bank] = cnt;",
        "void GPU::MapVRAM_CD(u32 bank, u8 cnt) noexcept\n{\n    cnt &= 0x9F;\n\n    u8 oldcnt = VRAMCNT[bank];\n    const bool cpuOnly = (cnt & 0x87) == 0x82;\n    if (oldcnt != cnt && (cpuOnly || ((oldcnt & 0x87) == 0x80 && (cnt & 0x87) != 0x80)))\n        PrepareAmbientCaptureBankRemap(bank, cpuOnly);\n    VRAMCNT[bank] = cnt;"
    ],
    [
        "src/GPU.cpp",
        "void GPU::CheckCaptureStart()\n{",
        "void GPU::PrepareAmbientCaptureBankRemap(u32 bank, bool cpuOnly) noexcept\n{\n    // Opt-in: existing software/GL renderers retain their original contract.\n    if (!Rend || !Rend->PrepareCaptureBankRemap(bank)) return;\n    for (u32 b = 0; b < 4; ++b)\n    {\n        const u16 flags = VRAMCaptureBlockFlags[(bank << 2) | b];\n        if (!(flags & CBFlag_IsCapture)) continue;\n        const u32 start = flags & 3, size = (flags >> 6) & 3;\n        if (!cpuOnly && Rend->CaptureFullyCovered(bank, start, size))\n        {\n            // Raw VRAM must also be coherent for mixed-format consumers.\n            if (!(flags & CBFlag_Synced) || Rend->CaptureSyncPending(bank, start, size))\n            {\n                Rend->SyncVRAMCapture(bank, start, size, (flags & CBFlag_Complete));\n                VRAMCBFlagsOr(bank, start, CBFlag_Synced);\n            }\n            continue;\n        }\n        Rend->SyncVRAMCapture(bank, start, size, (flags & CBFlag_Complete));\n        Rend->RetireCapture(bank, start, size);\n        VRAMCBFlagsClear(bank, start);\n    }\n}\n\nvoid GPU::CheckCaptureStart()\n{"
    ],
    [
        "src/GPU.cpp",
        "            info[b] = flags & 0xF;",
        "            info[b] = Rend && Rend->AmbientCaptureMetadata() ? flags : (flags & 0xF);"
    ],
    [
        "src/GPU.cpp",
        "            info[b] = cbf & 0xF;",
        "            info[b] = Rend && Rend->AmbientCaptureMetadata() ? cbf : (cbf & 0xF);"
    ],
    [
        "src/GPU.h",
        "    int GetCaptureBlock_LCDC(u32 offset);",
        "    int GetCaptureBlock_LCDC(u32 offset);\n    // Native batching and recovery must match both owner and size.\n    u16 GetAmbientCaptureFlags(u32 bank, u32 block) const noexcept {\n        return bank < 4 && block < 4 ? VRAMCaptureBlockFlags[bank*4+block] : 0;\n    }"
    ],
    [
        "src/GPU.cpp",
        "void GPU::SyncAllVRAMCaptures()\n{\n    for (u32 b = 0; b < 16; b++)\n    {\n        u16 flags = VRAMCaptureBlockFlags[b];\n        if (!(flags & CBFlag_IsCapture))\n            continue;\n        if (flags & CBFlag_Synced)\n            continue;\n\n        u32 bank = b >> 2;\n        u32 start = flags & 0x3;\n        u32 len = (flags >> 6) & 0x3;\n\n        Rend->SyncVRAMCapture(bank, start, len, (flags & CBFlag_Complete));\n        VRAMCBFlagsClear(bank, start);\n    }\n}\n",
        "void GPU::SyncAllVRAMCaptures()\n{\n    if (!Rend) return;\n    // The native renderer may retire one batch per physical bank.\n    // The ordinary callbacks below still handle legacy renderers and\n    // any owners not included in the batch.\n    for (u32 bank = 0; bank < 4; ++bank)\n        Rend->SyncAmbientCaptureBank(bank);\n    for (u32 b = 0; b < 16; b++)\n    {\n        u16 flags = VRAMCaptureBlockFlags[b];\n        if (!(flags & CBFlag_IsCapture))\n            continue;\n        u32 bank = b >> 2;\n        u32 start = flags & 0x3;\n        u32 len = (flags >> 6) & 0x3;\n        if (!(flags & CBFlag_Synced) || Rend->CaptureSyncPending(bank, start, len))\n            Rend->SyncVRAMCapture(bank, start, len, (flags & CBFlag_Complete));\n\n        // SyncAll is used before replacing the renderer and saving state.\n        // Even a previously synced capture must lose its GPU mapping.\n        VRAMCBFlagsClear(bank, start);\n    }\n}\n"
    ]
]
NATIVE_ENGINE_SOURCES = tuple(p[0] for p in NATIVE_ENGINE_PATCHES)


def prepare_native_engine(root):
    root = Path(root)
    changes = {}
    for relative, old, new in NATIVE_ENGINE_PATCHES:
        path = root / relative
        source = changes[path] if path in changes else path.read_text()
        changes[path] = replace(source, old, new, f"Vulkan engine {relative}")
    for path, source in changes.items():
        path.write_text(source)
