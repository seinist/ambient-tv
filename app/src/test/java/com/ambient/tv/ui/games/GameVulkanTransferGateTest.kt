package com.ambient.tv.ui.games

import com.ambient.tv.games.GameHdrToneMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class GameVulkanTransferGateTest {
    private val allDisplay = GameHdrDisplayCapabilities(hdr10 = true, hlg = true)
    private val allSurface = GameVulkanSurfaceFormats(1 or 2 or 4 or 8 or 16)

    @Test fun manualInputIsNotInferredFromVulkanPrecision() {
        assertEquals(GameVulkanTransferMode.SDR, GameVulkanTransferMode.forInput(GameHdrToneMap.OFF))
        assertEquals(GameVulkanTransferMode.PQ_BT2020, GameVulkanTransferMode.forInput(GameHdrToneMap.PQ))
        assertEquals(GameVulkanTransferMode.HLG_BT2020, GameVulkanTransferMode.forInput(GameHdrToneMap.HLG))
        assertEquals(GameVulkanTransferMode.SCRGB_LINEAR, GameVulkanTransferMode.forInput(GameHdrToneMap.SCRGB))
        assertTrue(GameVulkanTransferGate.supported(GameVulkanTransferMode.SDR, allDisplay, allSurface))
        assertTrue(GameVulkanTransferGate.supported(GameVulkanTransferMode.PQ_BT2020, allDisplay, allSurface))
        assertTrue(GameVulkanTransferGate.supported(GameVulkanTransferMode.HLG_BT2020, allDisplay, allSurface))
        assertTrue(GameVulkanTransferGate.supported(GameVulkanTransferMode.SCRGB_LINEAR, allDisplay, allSurface))
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.SCRGB_LINEAR, allDisplay, GameVulkanSurfaceFormats(1 or 4)))
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.SCRGB_LINEAR, allDisplay.copy(hdr10 = false, hlg = false), allSurface))
    }

    @Test fun onlyHardwareVulkanProbeWritesUiSourceEvidence() {
        for (transfer in GameVulkanTransferMode.entries + listOf(null)) {
            assertEquals(transfer?.nativeCode ?: 0,
                GameVulkanTransferGate.probeCoreSourceTransfer(true, transfer))
            assertNull(GameVulkanTransferGate.probeCoreSourceTransfer(false, transfer))
        }
    }

    @Test fun sourceTransitionsRevokeOnlyStaleHardwareProofOrUnsupportedHdr() {
        val transfers = GameVulkanTransferMode.entries + listOf(null)
        for (diagnostic in listOf(false, true)) for (output in GameVulkanTransferMode.entries)
            for (vulkanCore in listOf(false, true)) for (previous in transfers) for (next in transfers) {
                val expected = when {
                    !diagnostic || previous == next -> GameVulkanTransferGate.SourceTransition.NONE
                    output != GameVulkanTransferMode.SDR && next != output ->
                        GameVulkanTransferGate.SourceTransition.DISABLE_DIAGNOSTIC
                    vulkanCore && (previous ?: GameVulkanTransferMode.SDR) !=
                        (next ?: GameVulkanTransferMode.SDR) ->
                        GameVulkanTransferGate.SourceTransition.RESET_PRESENTATION
                    else -> GameVulkanTransferGate.SourceTransition.REPROBE
                }
                assertEquals(expected, GameVulkanTransferGate.sourceTransition(
                    diagnostic, output, vulkanCore, previous, next))
            }
    }

    @Test fun sessionInputModeMatchesAvailableCoreAndFrontendPaths() {
        for (input in GameHdrToneMap.entries) {
            assertEquals(input, GameVulkanTransferGate.sessionInputMode(input, true, false, false))
            assertEquals(input, GameVulkanTransferGate.sessionInputMode(input, false, true, true))
            assertEquals(GameHdrToneMap.OFF, GameVulkanTransferGate.sessionInputMode(input, false, false, false))
            assertEquals(if (input == GameHdrToneMap.SCRGB) input else GameHdrToneMap.OFF,
                GameVulkanTransferGate.sessionInputMode(input, false, true, false))
        }
    }

    @Test fun softwareChoicesUseNextStartCapabilitiesWithoutHidingActiveInput() {
        for (active in GameHdrToneMap.entries) for (choice in GameHdrToneMap.entries) {
            assertEquals(choice == active || choice == GameHdrToneMap.OFF || choice == GameHdrToneMap.SCRGB,
                GameVulkanTransferGate.softwareInputChoiceAvailable(choice, active, false, allDisplay))
            assertTrue(GameVulkanTransferGate.softwareInputChoiceAvailable(choice, active, true, allDisplay))
        }
        assertFalse(GameVulkanTransferGate.softwareInputChoiceAvailable(
            GameHdrToneMap.PQ, GameHdrToneMap.OFF, true, allDisplay.copy(hdr10 = false)))
        assertFalse(GameVulkanTransferGate.softwareInputChoiceAvailable(
            GameHdrToneMap.HLG, GameHdrToneMap.OFF, true, allDisplay.copy(hlg = false)))
    }

    @Test fun earlyLibretroHdr10CapabilityIsNeverConfusedWithHdrActiveOutput() {
        assertEquals(1, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.PQ, allDisplay, vulkanCore = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.PQ, allDisplay.copy(hdr10 = false), vulkanCore = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.PQ, allDisplay, vulkanCore = false))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.HLG, allDisplay, vulkanCore = true))
        assertEquals(2, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.SCRGB, allDisplay, vulkanCore = true))
        assertEquals(2, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.SCRGB, allDisplay.copy(hdr10 = false, hlg = false), vulkanCore = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.SCRGB, allDisplay, vulkanCore = false))
        assertEquals(2, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.SCRGB, allDisplay, vulkanCore = false, softwareCore = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.PQ, allDisplay, vulkanCore = false, softwareCore = true))
        assertEquals(1, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.PQ, allDisplay, vulkanCore = false, softwareCore = true, softwareNativeOutput = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.PQ, allDisplay.copy(hdr10 = false), vulkanCore = false,
            softwareCore = true, softwareNativeOutput = true))
        assertEquals(3, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.HLG, allDisplay, vulkanCore = false, softwareCore = true, softwareNativeOutput = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.HLG, allDisplay.copy(hlg = false), vulkanCore = false, softwareCore = true, softwareNativeOutput = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.HLG, allDisplay, vulkanCore = false, softwareCore = true))
        assertEquals(0, GameVulkanTransferGate.configuredCoreOutputMode(
            GameHdrToneMap.OFF, allDisplay, vulkanCore = true))
    }

    @Test fun displayAndActualWindowFormatMustBothSupportTheSameEotf() {
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.PQ_BT2020,
            allDisplay.copy(hdr10 = false), allSurface))
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.HLG_BT2020,
            allDisplay.copy(hlg = false), allSurface))
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.PQ_BT2020,
            allDisplay, GameVulkanSurfaceFormats(1 or 2 or 8)))
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.HLG_BT2020,
            allDisplay, GameVulkanSurfaceFormats(1 or 2 or 4)))
        assertFalse(GameVulkanTransferGate.supported(GameVulkanTransferMode.HLG_BT2020,
            allDisplay, GameVulkanSurfaceFormats(8)))
    }

    @Test fun actualNativeResultMustMatchRequestedTransferNotOnlyPresentBit() {
        val sdr = GameVulkanSdrStatus(7)
        val pq = GameVulkanSdrStatus(7 or 16)
        val hlg = GameVulkanSdrStatus(7 or 32)
        assertTrue(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.SDR, sdr))
        assertTrue(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.PQ_BT2020, pq))
        assertTrue(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.HLG_BT2020, hlg))
        assertFalse(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.PQ_BT2020, sdr))
        assertFalse(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.HLG_BT2020, pq))
        assertFalse(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.SDR, hlg))
        assertFalse(GameVulkanTransferGate.frameConfirmed(GameVulkanTransferMode.PQ_BT2020,
            GameVulkanSdrStatus(1 or 8 or 16)))
    }
}
