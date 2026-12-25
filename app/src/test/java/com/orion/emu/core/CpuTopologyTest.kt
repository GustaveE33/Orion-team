package com.orion.emu.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CpuTopologyTest {
    @Test
    fun bigLittleAndPrimeClustersSkipLittleCores() {
        val oneThreeFour = listOf<Long?>(2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_800_000, 2_800_000, 2_800_000, 3_200_000)
        assertEquals(listOf(4, 5, 6, 7), CpuTopology.performanceCores(8, oneThreeFour))
        assertEquals("4,5,6,7", CpuTopology.defaultCpuList(8, oneThreeFour))
        assertEquals("4,5,6,7", CpuTopology.defaultWow64CpuList(8, oneThreeFour))

        val fourFour = listOf<Long?>(1_800_000, 1_800_000, 1_800_000, 1_800_000, 2_600_000, 2_600_000, 2_600_000, 2_600_000)
        assertEquals("4,5,6,7", CpuTopology.defaultCpuList(8, fourFour))
    }

    @Test
    fun narrowTwoPlusSixKeepsAllCoresFor64BitAndUsesFastPairForWow64() {
        val twoSix = listOf<Long?>(2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 3_000_000, 3_000_000)
        assertEquals(listOf(6, 7), CpuTopology.performanceCores(8, twoSix))
        assertEquals("0,1,2,3,4,5,6,7", CpuTopology.defaultCpuList(8, twoSix))
        assertEquals("6,7", CpuTopology.defaultWow64CpuList(8, twoSix))
    }

    @Test
    fun homogeneousOrUnreadableSysfsFallsBackSafely() {
        val same = List<Long?>(8) { 2_400_000 }
        assertEquals("0,1,2,3,4,5,6,7", CpuTopology.defaultCpuList(8, same))
        assertEquals("4,5,6,7", CpuTopology.defaultWow64CpuList(8, same))

        val unknown = List<Long?>(8) { null }
        assertEquals("0,1,2,3,4,5,6,7", CpuTopology.defaultCpuList(8, unknown))
        assertEquals("4,5,6,7", CpuTopology.defaultWow64CpuList(8, unknown))
    }
}
