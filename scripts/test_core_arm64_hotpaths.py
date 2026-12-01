"""Run actual production NEON replacements, not a lane model, on AArch64."""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES
from test_core_opera_scanline import source as opera_source
import test_core_second_cohort_evidence as second_cohort
import test_core_o2em_audio as o2em_audio


NATIVE_ARM64_CASES = (
    "test_core_handy_blend.HandyBlendTest.test_differential",
    "test_core_handy_suzy.HandySuzyTest.test_exact_sprite_dispatch",
    "test_core_handy_mikie.HandyMikieTest.test_exact_display_line",
    "test_core_gambatte_blend.GambatteBlendTest.test_differential",
    "test_core_race_plot.RacePlotTest.test_all_patterns",
    "test_core_race_clip.RaceClipTest.test_exact_clip",
    "test_core_race_clip.RaceClipTest.test_complete_scrollplane",
    "test_core_mgba_blend.MgbaBlendTest.test_scalar_and_vector_differential",
    "test_core_gpsp_mix.GpspMixTest.test_native_differential",
    "test_core_fceumm_delay.FceummDelayTest.test_native",
    "test_core_snes9x_hires.Snes9xHiresTest.test_native_inplace",
    "test_core_wswan_rotation.WonderSwanRotationTest.test_pinned_scalar_and_optimized_pixels",
    "test_core_ngp_scanline.NgpScanlineTest.test_exact_packed_values_and_tails",
    "test_core_stella_blend.StellaBlendTest.test_differential",
    "test_core_mgba_software_frame.MgbaSoftwareFrameTest.test_baseline_and_optimized_postprocessing",
    "test_core_virtualboy_vip.VirtualBoyVipTest.test_exact_brightness_and_lazy_combined_lut",
    "test_core_virtualboy_vip.VirtualBoyVipTest.test_mode_dispatch_and_link_evidence",
    "test_core_a5200_ghost.A5200GhostTest.test_differential",
    "test_core_nestopia_stereo.NestopiaStereoTest.test_differential",
    "test_core_nestopia_stereo.NestopiaStereoTest.test_audio_length_contract",
    "test_core_picodrive_cdda.PicoDriveCddaTest.test_native",
    "test_core_sgx_vdc.SuperGrafxVdcTest.test_exact_vdc_cache",
    "test_core_sgx_vpc.SuperGrafxVpcTest.test_exact_scanlines",
    "test_core_sgx_sprite.SuperGrafxSpriteTest.test_exact_sprite_dispatch",
    "test_core_pce_sat_dma.PceSatDmaTest.test_exact_dma_transfers",
    "test_core_mgba_audio.MgbaAudioTest.test_downsample_chunk_boundaries",
    "test_core_mgba_audio.MgbaAudioTest.test_upsample_chunk_boundaries",
    "test_core_lynx_mikie.LynxMikieTest.test_native_scanline",
    "test_core_lynx_collision.LynxCollisionTest.test_exact_sprite_dispatch",
    "test_core_prosystem_resample.ProsystemResampleTest.test_bupchip_interpolation",
    "test_core_mesen_scanline.MesenScanlineTest.test_exact_frames",
    "test_core_pce_sprite.PceSpriteTest.test_exact_sprite_blend",
    "test_core_sameboy_audio.SameBoyAudioTest.test_default_and_optimized_source_contract",
    "test_core_sameboy_audio.SameBoyAudioTest.test_native_audio_buffer",
    "test_core_prosystem_frame.ProsystemFrameTest.test_presentation",
    "test_core_wswan_tile.WonderSwanTileTest.test_exact_tile_cache",
    "test_core_wswan_window.WonderSwanWindowTest.test_exact_foreground_window",
    "test_core_wswan_color_tile.WonderSwanColorTileTest.test_exact_color_tile_composition",
    "test_core_wswan_sprite.WonderSwanSpriteTest.test_exact_sprite_composition",
    "test_core_wswan_palette.WonderSwanPaletteTest.test_exact_resolved_palette",
    "test_core_wswan_mono.WonderSwanMonoTest.test_exact_mono_scanout",
    "test_core_gearcoleco_sprites.GearcolecoSpriteTest.test_exact_sprite_loops",
    "test_core_freeintv_cart.FreeIntvCartTest.test_native",
    "test_core_flycast_palette_hash.FlycastPaletteHashTest.test_native",
    "test_core_freeintv_squares.FreeIntvSquaresTest.test_native",
    "test_core_freeintv_mob.FreeIntvMobTest.test_native",
    "test_core_flycast_plvq.FlycastPlvqTest.test_native",
    "test_core_flycast_vq.FlycastVqTest.test_native",
    "test_core_freeintv_tile.FreeIntvTileTest.test_native",
    "test_core_freeintv_blank.FreeIntvBlankTest.test_native",
    "test_core_freeintv_lifecycle.FreeIntvLifecycleTest.test_public_profile_patch_application",
    "test_core_freeintv_bios.FreeIntvBiosTest.test_native",
    "test_core_nestopia_frame.NestopiaFrameTest.test_native",
    "test_core_nestopia_crosshair.NestopiaCrosshairTest.test_default_profile_patch",
    "test_core_nestopia_crosshair.NestopiaCrosshairTest.test_native",
    "test_core_beetle_psx_scanout.BeetlePsxScanoutTest.test_scanout_integration",
    "test_core_beetle_psx_scanout.BeetlePsxScanoutTest.test_native",
    "test_core_gearcoleco_palette.GearcolecoPaletteTest.test_native",
    "test_core_freeintv_scale.FreeIntvScaleTest.test_native",
    "test_core_freeintv_lifecycle.FreeIntvLifecycleTest.test_startup_asset_routing",
    "test_core_freeintv_lifecycle.FreeIntvLifecycleTest.test_native",
    "test_core_flycast_yuv.FlycastYuvTest.test_native",
    "test_core_flycast_planar.FlycastPlanarTest.test_native",
    "test_core_freeintv_stic.FreeIntvSticTest.test_native",
    "test_core_fceumm_frame.FceummFrameTest.test_loans_and_ntsc_routing",
    "test_core_beetle_psx_vram_copy.BeetlePsxVramCopyTest.test_native",
    "test_core_swanstation_rgb24.SwanStationRgb24Test.test_profiles",
    "test_core_swanstation_rgb24.SwanStationRgb24Test.test_frame_integration",
    "test_core_swanstation_rgb24.SwanStationRgb24Test.test_native",
    "test_core_genesis_pattern.GenesisPatternTest.test_cache_update_and_dirty_flags",
    "test_core_genesis_pattern.GenesisPatternTest.test_native",
    "test_core_vice_crop.ViceCropTest.test_native",
    "test_core_prosystem_audio.ProsystemAudioTest.test_pokey_and_stereo",
    "test_core_pcsx_rgb888.PcsxRgb888Test.test_native",
    "test_core_pcsx_rgb565.PcsxRgb565Test.test_adapter",
    "test_core_pcsx_rgb565.PcsxRgb565Test.test_native_vector",
    "test_core_pcsx_cspace.PcsxCspaceTest.test_native",
    "test_core_flycast_indexed.FlycastIndexedTest.test_native",
    "test_core_freeintv_psg.FreeIntvPsgTest.test_native",
    "test_core_race_sprite_sort.RaceSpriteSortTest.test_exact_sort",
    "test_core_pokemini_audio.PokeMiniAudioTest.test_audio_compatibility",
    "test_core_pokemini_shift.PokeMiniShiftTest.test_signed_shifts_and_all_supported_scales",
    "test_core_nestopia_renderer.NestopiaRendererTest.test_native",
    "test_core_nestopia_overscan.NestopiaOverscanTest.test_native",
    "test_core_freeintv_audio_reset.FreeIntvAudioResetTest.test_native",
    "test_core_freeintv_audio_batch.FreeIntvAudioBatchTest.test_native",
    "test_core_gearcoleco_loan.GearcolecoLoanTest.test_exact_frame_transitions",
    "test_core_gearcoleco_loan.GearcolecoLoanTest.test_missing_firmware_geometry",
    "test_core_handy_cart.HandyCartTest.test_exact_cart_loading",
    "test_core_nestopia_lifecycle.NestopiaLifecycleTest.test_native",
    "test_core_nestopia_state_input.NestopiaStateInputTest.test_native",
    "test_core_vecx_cart.VecxCartTest.test_native",
    "test_core_gambatte_accurate.GambatteAccurateTest.test_exact_accurate_ghost",
    "test_core_gambatte_ghost.GambatteGhostTest.test_exact_fast_ghost",
    "test_core_gambatte_audio.GambatteAudioTest.test_exact_audio_buffer",
    "test_core_gambatte_audio.GambatteAudioTest.test_exact_resampler_lifecycle",
    "test_core_gambatte_audio.GambatteAudioTest.test_public_profile_patch_application",
    "test_core_freeintv_alu.FreeIntvAluTest.test_native",
    "test_core_freeintv_cpu_wrap.FreeIntvCpuWrapTest.test_native",
    "test_core_gearcoleco_loader.GearcolecoLoaderTest.test_exact_loader",
    "test_core_gearcoleco_loader.GearcolecoLoaderTest.test_public_profile_loader",
    "test_core_handy_ram.HandyRamTest.test_exact_homebrew_ram",
    "test_core_handy_state.HandyStateTest.test_exact_stream",
    "test_core_handy_state.HandyStateTest.test_exact_cart_restore",
    "test_core_handy_state.HandyStateTest.test_exact_system_state",
    "test_core_nestopia_state_output.NestopiaStateOutputTest.test_native",
    "test_core_nestopia_state_output.NestopiaStateOutputTest.test_serialization_footer",
    "test_core_vecx_projection.VecxProjectionTest.test_native",
    "test_core_snes2010_blur.Snes2010BlurTest.test_native",
    "test_core_vecx_points.VecxPointsTest.test_native",
    "test_core_o2em_keyboard.O2emKeyboardTest.test_return_release_and_baseline_dispatch",
    "test_core_o2em_media.O2emMediaTest.test_rom_geometry_and_ghost_history",
    "test_core_o2em_options.O2emOptionsTest.test_percent_options",
    "test_core_vecx_state.VecxStateTest.test_native",
    "test_core_vecx_vbo.VecxVboTest.test_native",
    "test_core_vecx_gles_mesh.VecxGlesMeshTest.test_native",
    "test_core_race_sprite_clip.RaceSpriteClipTest.test_exact_double_sided_clip",
    "test_core_nestopia_chunk.NestopiaChunkTest.test_native",
    "test_core_nestopia_input.NestopiaInputTest.test_native",
    "test_core_nestopia_palette.NestopiaPaletteTest.test_native",
    "test_core_nestopia_wav.NestopiaWavTest.test_native",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_prboom_mouse_snapshot",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_tyrquake_palette_tails",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_vitaquake2_float_ring_wrap",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_pokemini_upmix",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_freeintv_audio_accumulation",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_virtualjaguar_mapped_axis_callbacks",
    "test_core_expansion_evidence.CoreExpansionEvidence.test_opera_digital_snapshot_and_fallback",
    "test_core_frame_transition_evidence.CoreFrameTransitionEvidence.test_vitaquake2_present_and_fallback",
    "test_core_second_cohort_evidence.SecondCohortEvidence.test_vecx_mask_and_scalar_paths",
    "test_core_second_cohort_evidence.SecondCohortEvidence.test_gearcoleco_palette_and_overscan",
    "test_core_vitaquake2_resolution.Vitaquake2ResolutionTest.test_native",
    "test_core_hotpath_patches.CoreHotpathTests.test_fixed_state_bounds_and_equivalence",
    "test_core_hotpath_patches.CoreHotpathTests.test_pce_input_snapshot",
    "test_core_hotpath_patches.CoreHotpathTests.test_sgx_mouse_button_equivalence",
    "test_core_hotpath_patches.CoreHotpathTests.test_mesen_save_buffer_equivalence",
    "test_core_hotpath_patches.CoreHotpathTests.test_sameboy_dual_screen_equivalence",
    "test_core_hotpath_patches.CoreHotpathTests.test_bsnes_snapshot_equivalence",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_ppsspp_adaptive_compute_width",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_picodrive_hash_folds_mirrored_pc_bits",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_snes2010_ntsc_downsample_in_place",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_flycast_ring_wrap_overflow_and_flush",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_melonds_full_screen_copy_skips_clear_only_when_safe",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_noods_direct_save_reader_and_writer",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_extended_bitmask_and_audio_equivalence",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_genesis_audio_and_snapshot_copy_equivalence",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_noods_pixel_doubling_neon_and_scalar_tails",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_panda_shader_cache_collision_accuracy_and_eviction",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_dolphin_texture_upload_packing_and_bounds",
    "test_core_o2em_audio.O2emAudioTest.test_native_scalar_and_neon_when_available",
    "test_core_opera_scanline.OperaScanlineTest.test_scalar_tail_and_guards",
    "test_core_ds_software_loans.DsSoftwareLoanTest.test_native",
    "test_core_software_loan_bounds.SoftwareLoanBoundsTest.test_native",
)


# The shared core-policy job runs every test_core_*.py module. Keep exceptions
# explicit so an added runtime regression in an existing native module cannot
# silently run only on the host. Codegen tests may need cross-target tools;
# static policy tests do not require a physical ARM processor.
HOST_ONLY_CASES = (
    # Cross-codegen / link evidence:
    "test_core_handy_blend.HandyBlendTest.test_arm_codegen",
    "test_core_gambatte_blend.GambatteBlendTest.test_arm_codegen",
    "test_core_race_plot.RacePlotTest.test_arm_codegen",
    "test_core_mgba_blend.MgbaBlendTest.test_aarch64_codegen",
    "test_core_gpsp_mix.GpspMixTest.test_neon_codegen",
    "test_core_fceumm_delay.FceummDelayTest.test_arm_codegen",
    "test_core_snes9x_hires.Snes9xHiresTest.test_arm_codegen",
    "test_core_wswan_rotation.WonderSwanRotationTest.test_arm64_codegen",
    "test_core_ngp_scanline.NgpScanlineTest.test_link_evidence_and_arm64_codegen",
    "test_core_stella_blend.StellaBlendTest.test_arm_codegen",
    "test_core_a5200_ghost.A5200GhostTest.test_arm_codegen",
    "test_core_nestopia_stereo.NestopiaStereoTest.test_arm_codegen",
    "test_core_picodrive_cdda.PicoDriveCddaTest.test_arm_codegen",
    "test_core_mgba_audio.MgbaAudioTest.test_arm_codegen",
    "test_core_beetle_psx_scanout.BeetlePsxScanoutTest.test_codegen",
    "test_core_flycast_yuv.FlycastYuvTest.test_codegen",
    "test_core_flycast_planar.FlycastPlanarTest.test_codegen",
    "test_core_beetle_psx_vram_copy.BeetlePsxVramCopyTest.test_arm_codegen",
    "test_core_swanstation_rgb24.SwanStationRgb24Test.test_arm_codegen",
    "test_core_genesis_pattern.GenesisPatternTest.test_arm_codegen",
    "test_core_vice_crop.ViceCropTest.test_arm_codegen",
    "test_core_pcsx_rgb888.PcsxRgb888Test.test_codegen",
    "test_core_pcsx_cspace.PcsxCspaceTest.test_arm_codegen",
    "test_core_snes2010_blur.Snes2010BlurTest.test_arm_codegen",
    "test_core_second_cohort_evidence.SecondCohortEvidence.test_o2em_aarch64_neon_codegen",
    # Static patch, registry and profile evidence:
    "test_core_freeintv_scale.FreeIntvScaleTest.test_scale_and_frame_contract_compose_for_all_public_profiles",
    "test_core_handy_suzy.HandySuzyTest.test_default_safety_patches",
    "test_core_sgx_vdc.SuperGrafxVdcTest.test_source_evidence",
    "test_core_sgx_vpc.SuperGrafxVpcTest.test_source_evidence_and_inner_drift",
    "test_core_lynx_mikie.LynxMikieTest.test_link_evidence",
    "test_core_lynx_collision.LynxCollisionTest.test_source_evidence",
    "test_core_prosystem_resample.ProsystemResampleTest.test_default_profile_only_applies_safe_resampler",
    "test_core_mesen_scanline.MesenScanlineTest.test_source_evidence",
    "test_core_pce_sprite.PceSpriteTest.test_source_evidence_and_guard",
    "test_core_wswan_tile.WonderSwanTileTest.test_source_evidence",
    "test_core_wswan_color_tile.WonderSwanColorTileTest.test_source_evidence",
    "test_core_beetle_psx_scanout.BeetlePsxScanoutTest.test_profiles",
    "test_core_flycast_planar.FlycastPlanarTest.test_source_evidence",
    "test_core_beetle_psx_vram_copy.BeetlePsxVramCopyTest.test_source_evidence",
    "test_core_vice_crop.ViceCropTest.test_registry_and_incremental_scope",
    "test_core_pcsx_rgb565.PcsxRgb565Test.test_default_evidence",
    "test_core_pcsx_cspace.PcsxCspaceTest.test_compatibility_and_source_evidence",
    "test_core_vecx_cart.VecxCartTest.test_compatibility_routing",
    # Lane model; real NEON is separately required by test_o2em_real_neon_blend.
    "test_core_second_cohort_evidence.SecondCohortEvidence.test_o2em_vector_arithmetic_stride_and_history",
    # Shared hotpath modules: patch/compile-only evidence and arithmetic model.
    "test_core_hotpath_patches.CoreHotpathTests.test_bsnes_pinned_anchors_fail_closed",
    "test_core_hotpath_patches.CoreHotpathTests.test_bsnes_arm_thumb_thinlto_link",
    "test_core_hotpath_patches.CoreHotpathTests.test_other_pinned_anchors",
    "test_core_hotpath_patches.CoreHotpathTests.test_fixed_state_source_transform",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_noods_compatibility_subset",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_ppsspp_worker_budget_gates_global_work_but_not_private_work",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_exact_anchor_application_and_atomic_rejection",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_ymir_neon_kernels_compile_without_implicit_vector_casts",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_extended_neon_kernels_compile",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_neon_kernels_compile_for_aarch64",
    "test_core_hotpath_remaining.RemainingCoreHotpathTests.test_packed_pixel_math_and_deadzone_equivalence",
    "test_core_o2em_audio.O2emAudioTest.test_arm_codegen",
    "test_core_opera_scanline.OperaScanlineTest.test_aarch64_neon_compiles",
)


# Dedicated production-intrinsic tests run separately from the mixed shards.
NATIVE_ARM64_AUX_CASES = (
    "test_o2em_real_neon_blend",
    "test_o2em_real_neon_audio",
    "test_opera_real_neon_scanline",
)


def required_native_test_result(suite):
    result = unittest.TestResult()
    suite.run(result)
    if result.testsRun != 1:
        raise AssertionError(f"Expected exactly one native test, got {result.testsRun}")
    if result.skipped:
        raise AssertionError(f"Native test skipped: {result.skipped}")
    if result.expectedFailures:
        raise AssertionError(f"Native test expected failure: {result.expectedFailures}")
    if not result.wasSuccessful():
        details = [failure for _, failure in result.errors + result.failures]
        details.extend(f"Unexpected success: {test.id()}" for test in result.unexpectedSuccesses)
        raise AssertionError("\n".join(details))
    return result


def suite_test_ids(suite):
    for test in suite:
        if isinstance(test, unittest.TestSuite):
            yield from suite_test_ids(test)
        else:
            yield test.id()


def native_registry_coverage(native, host_only, discovered):
    """Report unclassified, stale or overlapping selectors without running them."""
    native_set, host_set, discovered_set = map(set, (native, host_only, discovered))
    return {
        "duplicate_native": len(native) - len(native_set),
        "duplicate_host_only": len(host_only) - len(host_set),
        "duplicate_discovered": len(discovered) - len(discovered_set),
        "overlap": sorted(native_set & host_set),
        "unclassified": sorted(discovered_set - native_set - host_set),
        "stale": sorted((native_set | host_set) - discovered_set),
    }


def native_test_shard(cases, index, count):
    """Select a disjoint, deterministic subset without dropping test methods."""
    if len(set(cases)) != len(cases):
        raise ValueError("Duplicate native ARM64 test selector")
    if not 1 <= count <= len(cases) or not 0 <= index < count:
        raise ValueError("Invalid native ARM64 shard index/count")
    return cases[index::count]


class NativeArm64ShardTest(unittest.TestCase):
    def test_registered_selectors_resolve_without_running_native_tests(self):
        # Catch stale names and duplicate registrations on every host, before
        # scheduling the expensive required AArch64 jobs.
        self.assertTrue(NATIVE_ARM64_CASES)
        self.assertEqual(len(set(NATIVE_ARM64_CASES)), len(NATIVE_ARM64_CASES))
        for name in NATIVE_ARM64_CASES:
            with self.subTest(case=name):
                loader = unittest.TestLoader()
                suite = loader.loadTestsFromName(name)
                self.assertFalse(loader.errors, "\n".join(loader.errors))
                self.assertEqual(suite.countTestCases(), 1)
                self.assertEqual(next(iter(suite)).id(), name)


    def test_registered_modules_classify_every_method(self):
        modules = sorted({case.split(".", 1)[0] for case in NATIVE_ARM64_CASES + HOST_ONLY_CASES})
        discovered = []
        for module in modules:
            loader = unittest.TestLoader()
            suite = loader.loadTestsFromName(module)
            self.assertFalse(loader.errors, "\n".join(loader.errors))
            discovered.extend(suite_test_ids(suite))
        coverage = native_registry_coverage(NATIVE_ARM64_CASES, HOST_ONLY_CASES, discovered)
        self.assertFalse(any(coverage.values()), coverage)
        # A module may not lose all of its native test coverage merely by
        # moving its final selector to the host-only list.
        self.assertEqual(set(modules), {case.split(".", 1)[0] for case in NATIVE_ARM64_CASES})

    def test_registry_coverage_rejects_omissions_and_stale_exceptions(self):
        self.assertFalse(any(native_registry_coverage(("a",), ("b",), ("a", "b")).values()))
        self.assertEqual(native_registry_coverage(("a",), (), ("a", "b"))["unclassified"], ["b"])
        self.assertEqual(native_registry_coverage(("a",), ("b",), ("a",))["stale"], ["b"])
        self.assertEqual(native_registry_coverage(("a",), ("a",), ("a",))["overlap"], ["a"])
        self.assertEqual(native_registry_coverage(("a", "a"), (), ("a",))["duplicate_native"], 1)
        self.assertEqual(native_registry_coverage(("a",), ("b", "b"), ("a", "b"))["duplicate_host_only"], 1)
        self.assertEqual(native_registry_coverage(("a",), (), ("a", "a"))["duplicate_discovered"], 1)

    def test_auxiliary_registry_covers_all_dedicated_methods(self):
        methods = set(unittest.TestLoader().getTestCaseNames(NativeArm64Hotpaths))
        self.assertEqual(len(NATIVE_ARM64_AUX_CASES), len(set(NATIVE_ARM64_AUX_CASES)))
        self.assertEqual(methods, set(NATIVE_ARM64_AUX_CASES) | {
            "test_existing_core_arm64_differentials",
            "test_auxiliary_core_arm64_differentials",
        })

    def test_required_native_result_rejects_nonexecuted_or_unsuccessful_cases(self):
        class Probe(unittest.TestCase):
            def passing(self):
                pass

            @unittest.skip("not executed")
            def skipped(self):
                pass

            @unittest.expectedFailure
            def expected_failure(self):
                self.fail("not qualified")

            @unittest.expectedFailure
            def unexpected_success(self):
                pass

            def failing(self):
                self.fail("regression")

            def error(self):
                raise RuntimeError("runtime failure")

        self.assertEqual(required_native_test_result(unittest.TestSuite([Probe("passing")])).testsRun, 1)
        for method in ("skipped", "expected_failure", "unexpected_success", "failing", "error"):
            with self.subTest(method=method), self.assertRaises(AssertionError):
                required_native_test_result(unittest.TestSuite([Probe(method)]))
        for suite in (unittest.TestSuite(), unittest.TestSuite([Probe("passing"), Probe("passing")])):
            with self.assertRaisesRegex(AssertionError, "exactly one"):
                required_native_test_result(suite)

    def test_partition_covers_every_selector_exactly_once(self):
        for size in (1, 4, 17, 73):
            cases = tuple(f"test_module.Test.test_case_{i}" for i in range(size))
            for count in range(1, size + 1):
                shards = [native_test_shard(cases, index, count) for index in range(count)]
                self.assertEqual(set().union(*map(set, shards)), set(cases))
                self.assertEqual(sum(map(len, shards)), size)
                self.assertLessEqual(max(map(len, shards)) - min(map(len, shards)), 1)
                self.assertTrue(all(shards))
            self.assertEqual(native_test_shard(cases, 0, 1), cases)

    def test_invalid_or_duplicate_shard_configuration_fails(self):
        for index, count in ((-1, 1), (1, 1), (0, 0), (0, 3)):
            with self.subTest(index=index, count=count), self.assertRaises(ValueError):
                native_test_shard(("a", "b"), index, count)
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            native_test_shard(("a", "a"), 0, 1)


class NativeArm64Hotpaths(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if platform.machine().lower() not in {"aarch64", "arm64"}:
            if os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1":
                raise RuntimeError("Native AArch64 runner required")
            raise unittest.SkipTest("Requires real AArch64 NEON instructions")

    def execute(self, source):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "neon.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c99", "-O2", "-fno-strict-aliasing",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)

    def test_o2em_real_neon_blend(self):
        include = PATCHES["o2em"][0][2]
        guard = r"""
#if !defined(__aarch64__) || !defined(AMBIENT_O2EM_NEON)
#error Production NEON path must be enabled
#endif
"""
        cases = r"""
int main(void) {
    enum { STRIDE=131, HEIGHT=5, SIZE=STRIDE*HEIGHT+2 };
    uint16_t a[SIZE], b[SIZE], c[SIZE], d[SIZE];
    uint32_t seed=0x9e3779b9u;
    for (unsigned iteration=0;iteration<128;iteration++) {
        for (size_t width=0;width<=STRIDE;width++) {
            for (unsigned i=0;i<SIZE;i++) {
                seed=seed*1664525u+1013904223u; a[i]=b[i]=(uint16_t)(seed>>16);
                seed=seed*1664525u+1013904223u; c[i]=d[i]=(uint16_t)(seed>>16);
            }
            baseline(a+1,c+1,width,HEIGHT,STRIDE);
            candidate(b+1,d+1,width,HEIGHT,STRIDE);
            assert(!memcmp(a,b,sizeof a) && !memcmp(c,d,sizeof c));
        }
    }
    return 0;
}
"""
        for define in ("", "#define SUPPORT_ABGR1555 1\n"):
            with self.subTest(format=define or "RGB565"):
                self.execute(define + "#include <stdint.h>\n#include <stddef.h>\n#include <assert.h>\n" +
                             include + guard + second_cohort.SecondCohortEvidence.blend_source() + cases)

    def test_o2em_real_neon_audio(self):
        guard = r"""
#include <arm_neon.h>
#if !defined(__aarch64__)
#error Production NEON path requires AArch64
#endif
#define AMBIENT_O2EM_NEON 1
"""
        self.execute(o2em_audio.HEADERS + guard + o2em_audio.production_helper() + o2em_audio.HARNESS)

    def test_existing_core_arm64_differentials(self):
        # Reuse production-extracting NEON and scalar/renderer regression
        # harnesses on the required AArch64 runner. Reject skipped cases.
        cases = NATIVE_ARM64_CASES
        index = int(os.environ.get("AMBIENT_ARM64_SHARD_INDEX", "0"))
        count = int(os.environ.get("AMBIENT_ARM64_SHARD_COUNT", "1"))
        for name in native_test_shard(cases, index, count):
            with self.subTest(case=name):
                required_native_test_result(unittest.defaultTestLoader.loadTestsFromName(name))

    def test_auxiliary_core_arm64_differentials(self):
        for name in NATIVE_ARM64_AUX_CASES:
            with self.subTest(case=name):
                required_native_test_result(unittest.TestSuite([type(self)(name)]))


    def test_opera_real_neon_scanline(self):
        code = opera_source() + r"""
#if !defined(__aarch64__) || !defined(AMBIENT_VDLP_NEON)
#error Production NEON path must be enabled
#endif
#include <assert.h>
#include <string.h>
int main(void) {
    enum { MAX=257 };
    uint32_t src[MAX];
    uint16_t a[MAX+2], b[MAX+2];
    uint32_t c[MAX+2], d[MAX+2];
    for (unsigned base=0;base<65536;base+=256) {
        for (unsigned i=0;i<MAX;i++) src[i]=0xdead0000u | ((base+i)&65535u);
        for (int w=0;w<=MAX;w++) {
            memset(a,0x55,sizeof a); memset(b,0x55,sizeof b);
            reference_0RGB1555(src,a+1,w); optimized_0RGB1555(src,b+1,w);
            assert(!memcmp(a,b,sizeof a));
            reference_RGB565(src,a+1,w); optimized_RGB565(src,b+1,w);
            assert(!memcmp(a,b,sizeof a));
            memset(c,0x55,sizeof c); memset(d,0x55,sizeof d);
            reference_XRGB8888(src,c+1,w); optimized_XRGB8888(src,d+1,w);
            assert(!memcmp(c,d,sizeof c));
        }
    }
    return 0;
}
"""
        self.execute(code)


if __name__ == "__main__":
    unittest.main()
