package com.vincenthzr.locationspoofer.xposed.hooks.network

import org.junit.Assert.*
import org.junit.Test

class CellIdentityConstructorTest {
    // Mirrors the pulled API37 LTE constructor's delegation and base PLMN validation.
    class Lte {
        val mnc: String?
        val ci: Int
        constructor(mcc: Int, mnc: Int, ci: Int, pci: Int, tac: Int) {
            this.mnc = mnc.toString().takeIf { it.length in 2..3 }
            this.ci = ci
        }
        constructor(ci: Int, pci: Int, tac: Int, earfcn: Int, bands: IntArray, bandwidth: Int,
                    mcc: String, mnc: String, long: String, short: String, plmns: Collection<*>, csg: Any?) {
            this.mnc = mnc.takeIf { it.length in 2..3 }
            this.ci = ci
        }
    }
    class LegacyLte(val mcc: Int, val mnc: Int, val ci: Int, val pci: Int, val tac: Int)

    @Test fun `modern constructor preserves leading zero MNC`() {
        for (mnc in listOf("00", "01", "001", "123")) {
            val result = constructCompatibleCellIdentity("LTE", Lte::class.java, 460, "460",
                mnc.toInt(), mnc, 17001, 170017, 17) as Lte
            assertEquals(mnc, result.mnc)
            assertEquals(170017, result.ci)
        }
    }

    @Test fun `legacy-only frameworks retain integer constructor fallback`() {
        val result = constructCompatibleCellIdentity("LTE", LegacyLte::class.java, 460, "460",
            1, "01", 17001, 170017, 17) as LegacyLte
        assertEquals(1, result.mnc)
        assertEquals(170017, result.ci)
    }
}
