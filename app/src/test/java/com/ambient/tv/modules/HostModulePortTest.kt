package com.ambient.tv.modules

import com.ambient.tv.ui.games.RetroCorePort
import com.ambient.tv.ui.games.RetroFrontendPort
import com.ambient.tv.ui.games.RetroViewPort
import org.junit.Assert.*
import org.junit.Test

class HostModulePortTest {
    @Test fun noVendorTypesCrossHostPorts() {
        val ports = listOf(RetroCorePort::class.java, RetroFrontendPort::class.java, RetroViewPort::class.java)
        ports.flatMap { it.methods.toList() }.forEach { method ->
            val signature = method.toGenericString()
            assertFalse(signature, signature.contains("org.videolan.libvlc"))
            assertFalse(signature, signature.contains("com.swordfish.libretrodroid"))
        }
    }
}
