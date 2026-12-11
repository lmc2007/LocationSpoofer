package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import com.vincenthzr.locationspoofer.vendor.RomRules
import com.vincenthzr.locationspoofer.vendor.VendorProfile
import com.vincenthzr.locationspoofer.xposed.LocationHooker
import com.vincenthzr.locationspoofer.xposed.hooks.vendor.SystemComponent
import com.vincenthzr.locationspoofer.xposed.hooks.vendor.SystemVersionVendor
import com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.ColorOsVendor

/** API 37 profile. Private interfaces are checked before each delivery component installs. */
object ColorOs17Vendor : SystemVersionVendor(ColorOsVendor) {
    override val id = "coloros17"
    override val usesFrameworkBleDelivery = true
    override val usesFrameworkLocationDelivery = true
    override val usesFrameworkGnssDelivery = true
    override val requiresVirtualLocationOptIn = true

    override fun matchesVersion(profile: VendorProfile) = RomRules.isColorOs17(profile)

    override fun classCandidates(component: SystemComponent): List<String> = when (component) {
        SystemComponent.BLUETOOTH_SCAN_SERVICE -> listOf("com.android.bluetooth.le_scan.ScanController")
        SystemComponent.CONNECTIVITY_SERVICE -> listOf("android.net.connectivity.com.android.server.ConnectivityService")
        else -> super.classCandidates(component)
    }

    override fun installExtraHooks(hooker: LocationHooker, classLoader: ClassLoader) {
        super.installExtraHooks(hooker, classLoader)
        if (hooker.isBluetoothProcessInstance) {
            val ble = ColorOs17BleDelivery(hooker, classLoader)
            hooker.vendorExtraHooks.add(ble)
            ble.install()
        }
        if (hooker.isSystemServerProcess) {
            val availability = ColorOs16LocationAvailability(hooker, classLoader, "ColorOS17")
            hooker.vendorExtraHooks.add(availability)
            availability.install()
            val delivery = ColorOs16LocationDelivery(hooker, classLoader, "ColorOS17")
            hooker.vendorExtraHooks.add(delivery)
            delivery.install()
            val gnss = ColorOs17GnssDelivery(hooker, classLoader)
            hooker.vendorExtraHooks.add(gnss)
            gnss.install()
            val sensors = com.vincenthzr.locationspoofer.xposed.hooks.SystemAccelHooker(hooker)
            hooker.vendorExtraHooks.add(sensors)
            sensors.install()
            val steps = com.vincenthzr.locationspoofer.xposed.hooks.SystemStepHooker(hooker)
            hooker.vendorExtraHooks.add(steps)
            steps.install()
        }
    }
}
