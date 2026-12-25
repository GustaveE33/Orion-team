package com.orion.emu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WineSyncTest {
    @Test
    fun applySetsExclusiveVariablesForEveryMode() {
        val esync = EnvVars("PROTON_NO_ESYNC=1")
        WineSync.apply(esync, WineSync.ESYNC)
        assertEquals("1", esync.get("WINEESYNC"))
        assertEquals("0", esync.get("WINEFSYNC"))
        assertEquals("0", esync.get("WINENTSYNC"))
        assertEquals("0", esync.get("WINE_USE_NTSYNC"))
        assertEquals("0", esync.get("PROTON_USE_NTSYNC"))
        assertFalse(esync.has("PROTON_NO_ESYNC"))
        assertEquals("1", esync.get("PROTON_NO_FSYNC"))

        val ntsync = EnvVars("PROTON_NO_ESYNC=1 PROTON_NO_FSYNC=1")
        WineSync.apply(ntsync, WineSync.NTSYNC)
        assertEquals("0", ntsync.get("WINEESYNC"))
        assertEquals("0", ntsync.get("WINEFSYNC"))
        assertEquals("1", ntsync.get("WINENTSYNC"))
        assertEquals("1", ntsync.get("WINE_USE_NTSYNC"))
        assertEquals("1", ntsync.get("PROTON_USE_NTSYNC"))
        assertFalse(ntsync.has("PROTON_NO_ESYNC"))
        assertFalse(ntsync.has("PROTON_NO_FSYNC"))

        val fsync = EnvVars("PROTON_NO_FSYNC=1")
        WineSync.apply(fsync, WineSync.FSYNC)
        assertEquals("0", fsync.get("WINEESYNC"))
        assertEquals("1", fsync.get("WINEFSYNC"))
        assertEquals("0", fsync.get("WINENTSYNC"))
        assertEquals("1", fsync.get("PROTON_NO_ESYNC"))
        assertFalse(fsync.has("PROTON_NO_FSYNC"))

        val server = EnvVars()
        WineSync.apply(server, WineSync.WINESERVER)
        assertEquals("0", server.get("WINEESYNC"))
        assertEquals("0", server.get("WINEFSYNC"))
        assertEquals("0", server.get("WINENTSYNC"))
        assertEquals("1", server.get("PROTON_NO_ESYNC"))
        assertEquals("1", server.get("PROTON_NO_FSYNC"))
    }

    @Test
    fun inferAndResolveHonorExplicitSyncModeThenLegacyVariables() {
        assertNull(WineSync.inferFromEnvVars("DXVK_HUD=fps"))
        assertEquals(WineSync.NTSYNC, WineSync.inferFromEnvVars("WINEESYNC=1 PROTON_USE_NTSYNC=1"))
        assertEquals(WineSync.FSYNC, WineSync.inferFromEnvVars("WINEFSYNC=1"))
        assertEquals(WineSync.WINESERVER, WineSync.inferFromEnvVars("WINEESYNC=0"))

        assertEquals(WineSync.NTSYNC, WineSync.resolve(WineSync.ESYNC, WineSync.NTSYNC, "WINEESYNC=1", ""))
        assertEquals(WineSync.NTSYNC, WineSync.resolve(WineSync.ESYNC, "", "WINEESYNC=1", "WINENTSYNC=1"))
        assertEquals(WineSync.WINESERVER, WineSync.resolve("", "", "WINEESYNC=0", ""))
        assertEquals(WineSync.AUTO, WineSync.resolve("", "", "", ""))
        assertEquals(WineSync.NTSYNC, WineSync.effectiveMode(WineSync.AUTO, ntsyncSupported = true))
        assertEquals(WineSync.ESYNC, WineSync.effectiveMode(WineSync.AUTO, ntsyncSupported = false))

        val autoNt = EnvVars()
        WineSync.apply(autoNt, WineSync.AUTO, ntsyncSupported = true)
        assertEquals("1", autoNt.get("WINENTSYNC"))
        assertEquals("0", autoNt.get("WINEESYNC"))

        val autoEsync = EnvVars()
        WineSync.apply(autoEsync, WineSync.AUTO, ntsyncSupported = false)
        assertEquals("0", autoEsync.get("WINENTSYNC"))
        assertEquals("1", autoEsync.get("WINEESYNC"))
    }

    @Test
    fun stripSyncEnvVarsLeavesOtherVariablesIntact() {
        val cleaned = WineSync.stripSyncEnvVars("mesa_glthread=true WINEESYNC=1 PROTON_USE_NTSYNC=1 TU_DEBUG=noconform")
        assertEquals("mesa_glthread=true TU_DEBUG=noconform", cleaned)
    }
}
