package com.ambient.tv.ui.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameVulkanHdrSourceContractTest {
    @Test fun softwareHlgRequiresExclusiveAcceptedSourceContract() {
        val accepted = GameVulkanHdrSourceEvidence.observeSoftwareNegotiation(GameCoreHdrPixelHandshake(48))
        assertEquals(GameVulkanTransferMode.HLG_BT2020, accepted.transfer)
        assertEquals(9, accepted.primariesH273)
        assertEquals(18, accepted.transferH273)
        assertFalse(accepted.supports(GameVulkanTransferMode.PQ_BT2020))
        for (bits in listOf(0, 16, 51, 60)) {
            assertNull(GameVulkanHdrSourceEvidence.observeSoftwareNegotiation(GameCoreHdrPixelHandshake(bits)).transfer)
        }
    }

    private val beetleHdr = mapOf(
        "beetle_psx_hw_renderer" to "hardware_vk",
        "beetle_psx_hw_color_format" to "30bit_hdr",
    )
    private val accepted = GameCoreHdrPixelHandshake(3)

    @Test fun knownCoreNeedsAcceptedLibretroHdr10AndObservedTenBitVulkanImage() {
        val source = GameVulkanHdrSourceEvidence.observe(
            "mednafen_psx_hw", true, beetleHdr, GameVulkanCoreSourceFormat(64), accepted)
        assertEquals(GameVulkanTransferMode.PQ_BT2020, source.transfer)
        assertEquals(9, source.primariesH273)
        assertEquals(16, source.transferH273)
        assertTrue(source.supports(GameVulkanTransferMode.PQ_BT2020))
        assertFalse(source.supports(GameVulkanTransferMode.HLG_BT2020))
        assertNull(source.maxCll)
        assertNull(source.maxFall)
        assertNull(source.masteringMaxNits)
    }

    @Test fun optionAndTenBitNeverProveHdrWithoutCoreHandshake() {
        for (status in listOf(0, 1, 4, 5)) {
            val source = GameVulkanHdrSourceEvidence.observe(
                "mednafen_psx_hw", true, beetleHdr, GameVulkanCoreSourceFormat(64),
                GameCoreHdrPixelHandshake(status))
            assertNull(source.transfer)
        }
        assertFalse(GameCoreHdrPixelHandshake(1).hdr10Accepted)
        assertFalse(GameCoreHdrPixelHandshake(4).hdr10Accepted)
        assertTrue(GameCoreHdrPixelHandshake(3).hdr10Accepted)
        assertTrue(GameCoreHdrPixelHandshake(7).hdr10Accepted) // Rejected scRGB leaves accepted PQ intact.
        assertEquals("HDR10/PQ core pixel format rejected", GameCoreHdrPixelHandshake(1).description)
    }

    @Test fun bitDepthOrManualModeAloneNeverEstablishHdrSource() {
        val variants = listOf(
            GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", false, beetleHdr, GameVulkanCoreSourceFormat(64), accepted),
            GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr, GameVulkanCoreSourceFormat(37), accepted),
            GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr + ("beetle_psx_hw_color_format" to "24bit"), GameVulkanCoreSourceFormat(64), accepted),
            GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr + ("beetle_psx_hw_renderer" to "hardware_gl"), GameVulkanCoreSourceFormat(64), accepted),
            GameVulkanHdrSourceEvidence.observe("ppsspp", true, beetleHdr, GameVulkanCoreSourceFormat(64), accepted),
        )
        for (source in variants) {
            assertNull(source.transfer)
            assertFalse(source.supports(GameVulkanTransferMode.PQ_BT2020))
            assertFalse(source.supports(GameVulkanTransferMode.HLG_BT2020))
            assertTrue(source.supports(GameVulkanTransferMode.SDR))
        }
    }

    @Test fun beetleFp16FallbackRequiresAcceptedPqNotJustFloatStorage() {
        val fp16 = GameVulkanCoreSourceFormat(97)
        assertEquals(GameVulkanTransferMode.PQ_BT2020,
            GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr, fp16, accepted).transfer)
        assertNull(GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr, fp16).transfer)
        assertNull(GameVulkanHdrSourceEvidence.observe("ppsspp", true, beetleHdr, fp16, accepted).transfer)
        assertNull(GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true,
            beetleHdr + ("beetle_psx_hw_color_format" to "64bit_scrgb"), fp16, accepted).transfer)
    }

    @Test fun linearScRgbNeedsAcceptedHandshakeAndObservedVulkanFp16() {
        val fp16 = GameVulkanCoreSourceFormat(97)
        val acceptedScRgb = GameCoreHdrPixelHandshake(12)
        val source = GameVulkanHdrSourceEvidence.observe("test_core", true, emptyMap(), fp16, acceptedScRgb)
        assertEquals(GameVulkanTransferMode.SCRGB_LINEAR, source.transfer)
        assertEquals(1, source.primariesH273)
        assertEquals(8, source.transferH273)
        assertFalse(source.supports(GameVulkanTransferMode.PQ_BT2020))
        assertNull(source.masteringMaxNits)
        for (bits in listOf(0, 3, 4, 5, 8)) {
            assertNull(GameVulkanHdrSourceEvidence.observe("test_core", true, emptyMap(), fp16,
                GameCoreHdrPixelHandshake(bits)).transfer)
        }
        assertNull(GameVulkanHdrSourceEvidence.observe("test_core", false, emptyMap(), fp16, acceptedScRgb).transfer)
        assertNull(GameVulkanHdrSourceEvidence.observe("test_core", true, emptyMap(),
            GameVulkanCoreSourceFormat(64), acceptedScRgb).transfer)
    }

    @Test fun softwareNegotiationAllowsOnlyExplicitLinearFp16Contract() {
        for (bits in listOf(0, 1, 4, 5, 8, 15)) {
            val source = GameVulkanHdrSourceEvidence.observeSoftwareNegotiation(GameCoreHdrPixelHandshake(bits))
            assertNull(source.transfer)
            assertFalse(source.supports(GameVulkanTransferMode.SCRGB_LINEAR))
        }
        val source = GameVulkanHdrSourceEvidence.observeSoftwareNegotiation(GameCoreHdrPixelHandshake(12))
        assertEquals(GameVulkanTransferMode.SCRGB_LINEAR, source.transfer)
        assertEquals(1, source.primariesH273)
        assertEquals(8, source.transferH273)
        assertFalse(source.supports(GameVulkanTransferMode.PQ_BT2020))
        assertFalse(source.supports(GameVulkanTransferMode.HLG_BT2020))
        assertNull(source.masteringMaxNits)
    }

    @Test fun softwarePackedPqRequiresAcceptedDistinctHandshake() {
        for (bits in listOf(3, 7)) {
            val source = GameVulkanHdrSourceEvidence.observeSoftwareNegotiation(GameCoreHdrPixelHandshake(bits))
            assertEquals(GameVulkanTransferMode.PQ_BT2020, source.transfer)
            assertEquals(9, source.primariesH273)
            assertEquals(16, source.transferH273)
            assertFalse(source.supports(GameVulkanTransferMode.HLG_BT2020))
            assertFalse(source.supports(GameVulkanTransferMode.SCRGB_LINEAR))
            assertNull(source.masteringMaxNits)
        }
    }

    @Test fun conflictingAcceptedHardwareTransfersNeverProveHdr() {
        for (bits in listOf(15, 51, 60, 63)) {
            for (format in listOf(58, 64, 97)) {
                val source = GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true,
                    beetleHdr, GameVulkanCoreSourceFormat(format), GameCoreHdrPixelHandshake(bits))
                assertNull(source.transfer)
                assertTrue(source.supports(GameVulkanTransferMode.SDR))
            }
        }
        // A rejected HLG request must not revoke the valid PQ acceptance.
        assertEquals(GameVulkanTransferMode.PQ_BT2020,
            GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr,
                GameVulkanCoreSourceFormat(64), GameCoreHdrPixelHandshake(19)).transfer)
    }

    @Test fun allRawAcceptanceAndRequestBitsUseOneExclusiveContract() {
        for (bits in 0..63) {
            val mask = bits and 42
            val expected = when {
                mask == 2 && bits and 1 != 0 -> GameVulkanTransferMode.PQ_BT2020
                mask == 8 && bits and 4 != 0 -> GameVulkanTransferMode.SCRGB_LINEAR
                mask == 32 && bits and 16 != 0 -> GameVulkanTransferMode.HLG_BT2020
                else -> null
            }
            val handshake = GameCoreHdrPixelHandshake(bits)
            assertEquals(expected, handshake.acceptedTransfer)
            assertEquals(mask != 0 && expected == null, handshake.invalidAcceptance)
            assertEquals(expected, GameVulkanHdrSourceEvidence.observeSoftwareNegotiation(handshake).transfer)
            assertEquals(expected.takeIf { it == GameVulkanTransferMode.SCRGB_LINEAR ||
                it == GameVulkanTransferMode.PQ_BT2020 },
                GameVulkanHdrSourceEvidence.observe("mednafen_psx_hw", true, beetleHdr,
                    GameVulkanCoreSourceFormat(97), handshake).transfer)
        }
    }

    @Test fun diagnosticsClassifyEveryHandshakeWithoutClaimingDisplayHdr() {
        for (bits in 0..63) {
            val mask = bits and 42
            val expected = when {
                mask == 2 && bits and 1 != 0 -> GameCoreHdrPixelHandshake.Outcome.PQ_ACCEPTED
                mask == 8 && bits and 4 != 0 -> GameCoreHdrPixelHandshake.Outcome.SCRGB_ACCEPTED
                mask == 32 && bits and 16 != 0 -> GameCoreHdrPixelHandshake.Outcome.HLG_ACCEPTED
                mask != 0 -> GameCoreHdrPixelHandshake.Outcome.INCONSISTENT
                bits and 1 != 0 -> GameCoreHdrPixelHandshake.Outcome.PQ_REJECTED
                bits and 4 != 0 -> GameCoreHdrPixelHandshake.Outcome.SCRGB_REJECTED
                bits and 16 != 0 -> GameCoreHdrPixelHandshake.Outcome.HLG_REJECTED
                else -> GameCoreHdrPixelHandshake.Outcome.NOT_NEGOTIATED
            }
            assertEquals(expected, GameCoreHdrPixelHandshake(bits).outcome)
        }
    }

    @Test fun noSpeculativeHlgOrMasteringMetadata() {
        val source = GameVulkanHdrSourceEvidence.observe(
            "mednafen_psx_hw", true, beetleHdr, GameVulkanCoreSourceFormat(58), accepted)
        assertEquals(GameVulkanTransferMode.PQ_BT2020, source.transfer)
        assertNull(source.masteringMinNits)
        assertNull(source.masteringMaxNits)
        assertNull(source.maxCll)
        assertNull(source.maxFall)
    }
}
