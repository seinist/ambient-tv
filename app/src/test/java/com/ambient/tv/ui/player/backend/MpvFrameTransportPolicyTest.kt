package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.SvpOptions
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MpvFrameTransportPolicyTest {
    private val mc = MpvAccelerationPlan("vulkan", "mediacodec")
    private val resident = MpvImageOptions(frameTransport = "resident")

    @Test fun oldProfilesKeepAutomaticTransportAndSvpChoice() {
        val old = Json.decodeFromString(MpvImageOptions.serializer(), """{"svp":{"hardwareResident":true}}""")
        assertEquals("auto", old.frameTransport)
        assertTrue(old.svp.hardwareResident)
        assertEquals("auto", resident.copy(frameTransport = "invalid").normalized().frameTransport)
        val restored = Json.decodeFromString(MpvImageOptions.serializer(),
            Json.encodeToString(MpvImageOptions.serializer(), resident))
        assertEquals(resident, restored)
    }

    @Test fun generalInteropDoesNotRequireSvp() {
        val plan = mc.withFrameTransport(resident, supported = true, hdr = false)
        assertTrue(plan.residentInterop)
        assertFalse(plan.svpResident)
        assertEquals(MPV_ZERO_COPY_HWDEC, plan.hwdec)
        assertFalse(mc.withFrameTransport(MpvImageOptions(), true, false).residentInterop)
        assertFalse(mc.withFrameTransport(resident, false, false).residentInterop)
        assertFalse(mc.copy(decoder = "software").withFrameTransport(resident, true, false).residentInterop)
    }

    @Test fun automaticTransportUsesZeroCopyForSdrOnVulkanOnly() {
        val auto = MpvImageOptions()
        val plan = mc.withFrameTransport(auto, supported = true, hdr = false, autoResident = true)
        assertTrue(plan.residentInterop)
        assertEquals(MPV_ZERO_COPY_HWDEC, plan.hwdec)
        // Remembered failures (title or device) arrive as supported = false: copy-back stays.
        assertFalse(mc.withFrameTransport(auto, supported = false, hdr = false, autoResident = true).residentInterop)
        // Static HDR10/HLG stays on the GPU only as raw planes (exact YCbCr, no driver conversion).
        assertFalse(mc.withFrameTransport(auto, true, true, staticHdrAllowed = true, autoResident = true).residentInterop)
        mc.withFrameTransport(auto, true, true, staticHdrAllowed = true, planesSupported = true, autoResident = true).let {
            assertTrue(it.residentInterop)
            assertTrue(it.residentPlanes)
            assertTrue(it.staticHdrPlanes)
            assertEquals(MPV_ZERO_COPY_HWDEC, it.hwdec)
        }
        assertFalse(plan.staticHdrPlanes)
        assertFalse(mc.withFrameTransport(MpvImageOptions(frameTransport = "resident"), true, true,
            staticHdrAllowed = true, planesSupported = true, autoResident = true).staticHdrPlanes)
        assertFalse(mc.withFrameTransport(auto, true, true, planesSupported = true, autoResident = true).residentInterop)
        assertFalse(mc.withFrameTransport(auto, false, true, staticHdrAllowed = true, planesSupported = true, autoResident = true).residentInterop)
        assertFalse(mc.withFrameTransport(auto, true, true, staticHdrAllowed = true, planesSupported = true).residentInterop)
        assertFalse(mc.withFrameTransport(auto.copy(svpMode = "balanced"), true, true, staticHdrAllowed = true,
            planesSupported = true, autoResident = true).residentInterop)
        // HDR10+ and Dolby Vision keep their established routes unless resident is chosen.
        assertFalse(mc.withFrameTransport(auto, true, true, planesSupported = true, hdr10Plus = true,
            hdr10PlusSupported = true, autoResident = true).residentInterop)
        assertFalse(mc.withFrameTransport(auto, true, true, planesSupported = true, dovi = true,
            doviSupported = true, autoResident = true).residentInterop)
        // Explicit copy-back, SVP, OpenGL and Vulkan decoding are unchanged.
        assertFalse(mc.withFrameTransport(auto.copy(frameTransport = "copy"), true, false, autoResident = true).residentInterop)
        assertFalse(mc.withFrameTransport(auto.copy(svpMode = "balanced"), true, false, autoResident = true).residentInterop)
        assertFalse(MpvAccelerationPlan("gpu", "mediacodec").withFrameTransport(auto, true, false, autoResident = true).residentInterop)
        assertFalse(MpvAccelerationPlan("vulkan", "vulkan").withFrameTransport(auto, true, false, autoResident = true).residentInterop)
        // A CPU filter that needs readable frames without raw-plane support stays on copy-back.
        assertFalse(mc.withFrameTransport(auto.copy(denoise = "medium"), true, false, autoResident = true).residentInterop)
    }

    @Test fun rgbPlaneKeepsResidentForEveryShaderButNotForCpuFiltersOrSvp() {
        // Luma shaders run through their RGB twins, chroma shaders stay idle: no copy-back.
        for (o in listOf(resident.copy(scaler = "anime4k"), resident.copy(deblock = "medium"),
            resident.copy(sharpening = "adaptive"), resident.copy(denoise = "medium"),
            resident.copy(scaler = "nnedi3_nns32"), resident.copy(scaler = "fsr"), resident.copy(sharpening = "cas"),
            resident.copy(chromaScaler = "krig"), resident.copy(filmGrain = "light"))) {
            val plan = mc.withFrameTransport(o, true, false)
            assertTrue(o.toString(), plan.residentInterop)
            assertFalse(o.toString(), plan.residentPlanes)
        }
        assertFalse(mc.withFrameTransport(resident.copy(svpMode = "balanced"), true, false).residentInterop)
        val plan = mc.withFrameTransport(resident.copy(scaler = "nnedi3_nns32"), true, false)
        assertEquals(MPV_ZERO_COPY_HWDEC, plan.hwdecForProcessing(true, false, cpuFrames = false))
        assertEquals("mediacodec-copy", plan.hwdecForProcessing(true, false, cpuFrames = true))
        assertEquals("mediacodec-copy", plan.hwdecForProcessing(false, true, cpuFrames = false))
        assertFalse(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf("nnedi3_nns32"), false, false))
        assertFalse(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf("krig", "cas"), false, false))
        assertFalse(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf("deblock_medium"), false, false))
        assertTrue(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf("nnedi3_nns32"), true, false))
        assertTrue(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", emptyList(), false, true))
        assertTrue(mpvZeroCopyInteropFailed(plan, "mediacodec-copy"))
        // OpenGL zero-copy is one RGB plane too: luma shaders run as RGB twins there. Chroma
        // shaders have no twin and still reopen on copy-back (they would otherwise do nothing).
        val gl = MpvAccelerationPlan("gpu", "mediacodec", zeroCopy = true)
        assertFalse(mpvProcessingNeedsCopyBackReopen(gl, "mediacodec", listOf("nnedi3_nns32"), false, false))
        assertTrue(mpvProcessingNeedsCopyBackReopen(gl, "mediacodec", listOf("krig"), false, false))
        assertEquals("mediacodec-copy", gl.hwdecForProcessing(true, false, cpuFrames = false))
    }

    @Test fun nativePlaneInteropSupportsYuvShadersWithoutHostCopy() {
        for (scaler in listOf("nnedi3_nns32", "fsr", "nis", "artcnn16")) {
            val o = resident.copy(scaler = scaler)
            val plan = mc.withFrameTransport(o, true, false, planesSupported = true)
            assertTrue(scaler, plan.residentInterop)
            assertTrue(scaler, plan.residentPlanes)
            assertEquals(MPV_ZERO_COPY_HWDEC, plan.hwdecForProcessing(true, false, cpuFrames = false))
            assertEquals("mediacodec-copy", plan.hwdecForProcessing(true, false, cpuFrames = true))
            assertFalse(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf(scaler), false, false))
            assertTrue(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf(scaler), true, false))
            assertTrue(mpvProcessingNeedsCopyBackReopen(plan, "mediacodec", listOf(scaler), false, true))
        }
        assertFalse(mc.withFrameTransport(resident, true, false, planesSupported = true).residentPlanes)
        assertFalse(mc.withFrameTransport(resident.copy(svpMode = "balanced"), true, false, planesSupported = true).residentPlanes)
        assertFalse(mc.withFrameTransport(resident.copy(frameTransport = "copy"), true, false, planesSupported = true).residentPlanes)
    }

    @Test fun generalPreferenceOverridesSvpWithoutMutatingSavedOptions() {
        val saved = resident.copy(svpMode = "balanced")
        val effective = effectiveMpvImageOptions(saved, false, true)
        assertTrue(effective.svp.hardwareResident)
        assertFalse(saved.svp.hardwareResident)
        assertFalse(effectiveMpvImageOptions(saved.copy(frameTransport = "copy", svp = SvpOptions(hardwareResident = true)), false, true).svp.hardwareResident)
        val vlc = com.ambient.tv.data.local.VlcImageOptions(svpMode = "balanced", frameTransport = "resident")
        assertTrue(effectiveVlcImageOptions(vlc, false, true).svp.hardwareResident)
        assertFalse(effectiveVlcImageOptions(vlc.copy(frameTransport = "copy", svp = SvpOptions(hardwareResident = true)), false, true).svp.hardwareResident)
    }

    @Test fun automaticTransportUsesSvpZeroCopyOnMpvUnlessStandardWasPicked() {
        val auto = MpvImageOptions(svpMode = "balanced")
        assertTrue(effectiveMpvImageOptions(auto, false, true).svp.hardwareResident)
        // SVP's own "Standard" under Automatisch and a fixed copy-back stay copy-back.
        val standard = auto.copy(svp = SvpOptions(copyBackChosen = true))
        assertFalse(effectiveMpvImageOptions(standard, false, true).svp.hardwareResident)
        assertFalse(effectiveMpvImageOptions(auto.copy(frameTransport = "copy"), false, true).svp.hardwareResident)
        // Saved options are not rewritten, and VLC keeps its explicit opt-in.
        assertFalse(auto.svp.hardwareResident)
        assertFalse(effectiveVlcImageOptions(com.ambient.tv.data.local.VlcImageOptions(svpMode = "balanced"), false, true)
            .svp.hardwareResident)
        // Picking Standard after a quality probe must probe again.
        assertNotEquals(svpProbeOptions(auto.svp), svpProbeOptions(standard.svp))
    }

    @Test fun gpuDenoiseHasCpuFallbackAndDoesNotRunOnHdr() {
        val o = resident.copy(denoise = "medium")
        assertTrue("denoise_medium" in mpvImageShaderKeys(o, true))
        assertFalse("denoise_medium" in mpvImageShaderKeys(o, false, hdr = true))
        assertTrue("plex-denoise" in mpvCpuImageFilters(o, true))
        assertFalse("plex-denoise" in mpvCpuImageFilters(o, true, hardwareDenoise = true))
        assertTrue(mpvStartupRequiresCopyBack(o.copy(frameTransport = "auto")))
        assertFalse(mpvStartupRequiresCopyBack(o))
    }

    @Test fun staticHdrIsExplicitlyAllowedButDynamicHdrStaysOnEstablishedRoute() {
        assertFalse(mc.withFrameTransport(resident, true, true).residentInterop)
        assertTrue(mc.withFrameTransport(resident, true, true, staticHdrAllowed = true).residentInterop)
    }

    @Test fun hdr10plusNeedsRawPlaneCapabilityAndExplicitPreference() {
        assertFalse(mc.withFrameTransport(resident, true, true, hdr10Plus = true).residentInterop)
        assertFalse(mc.withFrameTransport(resident, true, true, planesSupported = true, hdr10Plus = true).residentInterop)
        val plan = mc.withFrameTransport(resident, true, true, planesSupported = true, hdr10Plus = true, hdr10PlusSupported = true)
        assertTrue(plan.residentInterop)
        assertTrue(plan.residentPlanes)
        assertTrue(plan.residentHdr10Plus)
        assertFalse(mc.withFrameTransport(resident.copy(frameTransport = "auto"), true, true,
            planesSupported = true, hdr10Plus = true, hdr10PlusSupported = true).residentHdr10Plus)
        assertFalse(mc.withFrameTransport(resident, true, true, planesSupported = true).residentInterop)
    }

    @Test fun dolbyRequiresItsOwnNativeFeatureAndRawPlanes() {
        assertFalse(mc.withFrameTransport(resident, true, true, planesSupported = true, dovi = true).residentInterop)
        assertFalse(mc.withFrameTransport(resident, true, true, dovi = true, doviSupported = true).residentInterop)
        val p = mc.withFrameTransport(resident, true, true, planesSupported = true, dovi = true, doviSupported = true)
        assertTrue(p.residentInterop && p.residentPlanes && p.residentDovi)
        assertFalse(p.residentHdr10Plus)
        assertFalse(mc.withFrameTransport(resident.copy(frameTransport = "copy"), true, true,
            planesSupported = true, dovi = true, doviSupported = true).residentDovi)
    }

    @Test fun nativeVulkanBwdifPreservesFieldRateAndUserAlgorithm() {
        val vk = MpvAccelerationPlan("vulkan", "vulkan")
        fun graph(key: String, single: Boolean = false, auto: Boolean = true,
            plan: MpvAccelerationPlan = vk, supported: Boolean = true,
            transport: String = "resident", cpu: Boolean = false) =
            mpvVulkanDeinterlaceGraph(key, auto, single, supported, plan, transport, cpu)
        assertEquals("bwdif_vulkan=mode=send_field:parity=auto:deint=interlaced", graph("auto"))
        assertEquals("bwdif_vulkan=mode=send_frame:parity=auto:deint=all", graph("bwdif2x", single = true, auto = false))
        assertEquals("bwdif_vulkan=mode=send_frame:parity=auto:deint=interlaced", graph("bwdif"))
        assertNull(graph("yadif2x"))
        assertNull(graph("nnedi2x"))
        assertNull(graph("auto", plan = mc))
        assertNull(graph("auto", supported = false))
        assertNull(graph("auto", transport = "copy"))
        assertNull(graph("auto", cpu = true))
    }

    @Test fun rawMediaCodecPlanesDoNotProveInterlacedFieldLayout() {
        val raw = mc.withFrameTransport(resident, true, false,
            planesSupported = true, preferDeinterlacePlanes = true)
        assertTrue(raw.residentInterop && raw.residentPlanes)
        assertEquals(MPV_ZERO_COPY_HWDEC, raw.hwdecForProcessing(false, false, cpuFrames = false))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(raw, "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(raw, "mediacodec-copy"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(raw, "vulkan"))
        assertNull(mpvVulkanDeinterlaceGraph("auto", true, false, true, raw, "resident", false))
        assertNull(mpvVulkanDeinterlaceGraph("auto", true, false, true, raw, "resident", true))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(raw.copy(residentDovi = true), "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(raw.copy(residentHdr10Plus = true), "mediacodec"))
        val certified = raw.copy(ahbFieldCertified = true)
        assertTrue(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec", "mpeg2video"))
        assertTrue(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec", "h264"))
        assertTrue(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec", "hevc"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec", "av1"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec-copy", "hevc"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified.copy(residentDovi = true), "mediacodec", "hevc"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified, "mediacodec-copy", "mpeg2video"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified.copy(residentPlanes = false), "mediacodec", "mpeg2video"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(certified.copy(residentDovi = true), "mediacodec", "mpeg2video"))
        assertEquals("bwdif_vulkan=mode=send_field:parity=auto:deint=all",
            mpvVulkanDeinterlaceGraph("bwdif2x", false, false, true, certified, "resident", false))
        val audit = raw.copy(ahbFieldAudit = true)
        assertTrue(mpvVulkanDeinterlaceDecoderEligible(audit, "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(audit, "mediacodec-copy"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(audit.copy(residentPlanes = false), "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(audit.copy(residentInterop = false), "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(audit.copy(residentDovi = true), "mediacodec"))
        assertFalse(mpvVulkanDeinterlaceDecoderEligible(audit.copy(forceCopyBack = true), "mediacodec"))
        assertEquals("bwdif_vulkan=mode=send_field:parity=auto:deint=all",
            mpvVulkanDeinterlaceGraph("bwdif2x", false, false, true, audit, "resident", false))
        assertNull(mpvVulkanDeinterlaceGraph("bwdif2x", false, false, true, audit, "resident", true))
        assertTrue(mc.withFrameTransport(resident, true, false, preferDeinterlacePlanes = true).residentInterop)
        assertFalse(mc.withFrameTransport(resident, true, false, preferDeinterlacePlanes = true).residentPlanes)
    }

    @Test fun dynamicHdrFallbackNeverNegotiatesOrdinaryMediaCodecCopyBack() {
        val dovi = mc.withFrameTransport(resident, true, true, planesSupported = true,
            dovi = true, doviSupported = true)
        assertEquals("mediacodec", dovi.hwdec)
        assertEquals("mediacodec", dovi.hwdecForProcessing(true, false, cpuFrames = false))
        assertEquals("vulkan-copy", dovi.hwdecForProcessing(true, false, cpuFrames = true))
        val hdrplus = mc.withFrameTransport(resident, true, true, planesSupported = true,
            hdr10Plus = true, hdr10PlusSupported = true)
        assertEquals("mediacodec", hdrplus.hwdec)
        val native = dovi.dynamicHdrFallback(vulkanDecode = true, cpuFrames = false)
        assertFalse(native.residentInterop)
        assertTrue(native.preserveDynamicMetadata)
        assertEquals("vulkan", native.hwdec)
        val secondary = fallbackMpvAcceleration(native, "renderer")
        assertTrue(secondary.preserveDynamicMetadata)
        assertEquals("gpu", secondary.output)
        assertEquals("no", secondary.hwdec)
        assertEquals("no", fallbackMpvAcceleration(dovi, "renderer").hwdec)
        assertEquals("vulkan-copy", native.hwdecForProcessing(true, true))
        assertEquals("vulkan-copy", dovi.dynamicHdrFallback(vulkanDecode = true, cpuFrames = true).hwdec)
        assertEquals("no", dovi.dynamicHdrFallback(vulkanDecode = false, cpuFrames = false).hwdec)
        val selected = mc.copy(decoder = "vulkan").withFrameTransport(resident, true, true, dovi = true)
        assertEquals("vulkan", selected.hwdec)
        assertEquals("vulkan-copy", selected.hwdecForProcessing(true, false, cpuFrames = true))
    }

    @Test fun observedTransportNeedsActualFrameFormats() {
        assertNull(mpvObservedFrameTransport("mediacodec", "mediacodec", null, "mediacodec", null, false))
        assertEquals("ahb-planes", mpvObservedFrameTransport("mediacodec", "vulkan", "p010", "vulkan", "mediacodec-planes-vulkan", false))
        assertNull(mpvObservedFrameTransport("mediacodec", "vulkan", "p010", "yuv420p10", "mediacodec-planes-vulkan", true))
        assertEquals("vulkan", mpvObservedFrameTransport("vulkan", "vulkan", "nv12", "vulkan", null, false))
        assertEquals("copy", mpvObservedFrameTransport("vulkan-copy", "yuv420p", null, "yuv420p", null, true))
    }

    @Test fun unavailableResidentDynamicHdrUsesMetadataPreservingDecoder() {
        for (dovi in listOf(false, true)) {
            val software = mc.withFrameTransport(resident, false, true, dovi = dovi, hdr10Plus = !dovi)
            assertFalse(software.residentDynamicHdr)
            assertTrue(software.preserveDynamicMetadata)
            assertEquals("no", software.hwdec)
            val vulkan = mc.withFrameTransport(resident, false, true, dovi = dovi,
                hdr10Plus = !dovi, nativeVulkanDecode = true)
            assertTrue(vulkan.preserveDynamicMetadata)
            assertEquals("vulkan", vulkan.hwdec)
            val gl = mc.copy(output = "gpu").withFrameTransport(resident, false, true, dovi = dovi,
                hdr10Plus = !dovi, nativeVulkanDecode = true)
            assertEquals("no", gl.hwdec)
            val direct = mc.copy(output = "direct").withFrameTransport(resident, false, true,
                dovi = dovi, hdr10Plus = !dovi)
            assertEquals("mediacodec", direct.hwdec)
        }
    }

    @Test fun copyBackKeepsDynamicHdrMetadata() {
        val copy = resident.copy(frameTransport = "copy")
        for (dovi in listOf(false, true)) {
            val mcPlan = mc.withFrameTransport(copy, true, true, dovi = dovi, hdr10Plus = !dovi)
            assertTrue(mcPlan.preserveDynamicMetadata)
            assertEquals("no", mcPlan.hwdec)
            val vkPlan = mc.copy(decoder = "vulkan").withFrameTransport(copy, true, true, dovi = dovi, hdr10Plus = !dovi)
            assertTrue(vkPlan.preserveDynamicMetadata)
            assertEquals("vulkan-copy", vkPlan.hwdec)
        }
    }

    @Test fun forcedCopyBackOverridesSvpAndNativeVulkanButNotSoftware() {
        val copy = resident.copy(frameTransport = "copy", svpMode = "balanced",
            svp = SvpOptions(hardwareResident = true))
        val planned = mc.withSvpResident(copy, true, false).withFrameTransport(copy, true, false)
        assertFalse(planned.svpResident)
        assertFalse(planned.residentInterop)
        assertEquals("mediacodec-copy", planned.hwdec)
        assertEquals("vulkan-copy,mediacodec-copy",
            mc.copy(decoder = "vulkan").withFrameTransport(copy, true, false).hwdec)
        assertEquals("no", mc.copy(decoder = "software").withFrameTransport(copy, true, false).hwdec)
        assertEquals("vulkan,mediacodec-copy",
            mc.copy(decoder = "vulkan").withFrameTransport(resident, true, false).hwdecForProcessing(true, false, cpuFrames = false))
    }
}
