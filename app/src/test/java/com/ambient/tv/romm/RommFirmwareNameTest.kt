package com.ambient.tv.romm

import com.ambient.tv.games.GameBios
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class RommFirmwareNameTest {
    @Test fun explicitRegionalNamesWinRegardlessOfCatalogOrderAndHash() {
        val a = "840481177270d5642a14ca71ee72844c"
        val b = "24a519c53f67b00640d0048ef7089105"
        val e = GameBios("bios_E.sms", a, "Master System EU")
        val u = GameBios("bios_U.sms", a, "Master System US")
        val j = GameBios("bios_J.sms", b, "Master System JP")
        val orders = listOf(listOf(e,u,j), listOf(e,j,u), listOf(u,e,j),
            listOf(u,j,e), listOf(j,e,u), listOf(j,u,e))
        for (bios in orders) {
            for (name in listOf(e.file,u.file,j.file)) {
                for (hash in listOf(a,b,a.uppercase(Locale.ROOT),null,"0".repeat(32))) {
                    assertEquals(name, rommFirmwareName(name, hash, bios))
                    assertEquals(name, rommFirmwareName(name.uppercase(Locale.ROOT), hash, bios))
                    assertEquals(name, rommFirmwareName(name.lowercase(Locale.ROOT), hash, bios))
                }
            }
            assertEquals("renamed.sms", rommFirmwareName("renamed.sms", a, bios))
            assertEquals("renamed.sms", rommFirmwareName("renamed.sms", a.uppercase(Locale.ROOT), bios))
            assertEquals(j.file, rommFirmwareName("renamed.sms", b, bios))
            assertEquals("renamed.sms", rommFirmwareName("renamed.sms", null, bios))
            assertEquals("renamed.sms", rommFirmwareName("renamed.sms", "0".repeat(32), bios))
            assertEquals(j.file, rommFirmwareName("renamed.sms", b, bios + bios))
            assertEquals("renamed.sms", rommFirmwareName("renamed.sms", b, emptyList()))
        }
    }
}
