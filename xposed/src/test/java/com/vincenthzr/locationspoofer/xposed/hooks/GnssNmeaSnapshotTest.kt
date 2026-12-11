package com.vincenthzr.locationspoofer.xposed.hooks

import org.junit.Assert.*
import org.junit.Test

class GnssNmeaSnapshotTest {
    private fun snapshot(count: Int) = buildGnssNmeaSnapshot(0, 37.4219999, -122.0840575, 123.5,
        3.0, 90.0, List(count) { i -> NmeaSatellite(if (i < 12) 5 else 1,
            if (i < 12) i + 1 else i - 11, 45f, 90f, 38f, i % 3 != 0) })
    private fun fields(sentence: String) = sentence.substringBefore('*').removePrefix("$").split(',')

    @Test fun `GSV describes every configured satellite and every group has a consistent total`() {
        for (count in listOf(4, 20, 32)) {
            val groups = snapshot(count).filter { fields(it)[0].endsWith("GSV") }.groupBy { fields(it)[0] }
            assertTrue(groups.isNotEmpty())
            val described = groups.values.sumOf { messages -> messages.sumOf { (fields(it).size - 4) / 4 } }
            assertEquals(count, described)
            for (messages in groups.values) {
                assertEquals((1..messages.size).toList(), messages.map { fields(it)[2].toInt() })
                assertTrue(messages.all { fields(it)[1].toInt() == messages.size })
                val total = messages.sumOf { (fields(it).size - 4) / 4 }
                assertTrue(messages.all { fields(it)[3].toInt() == total })
            }
        }
    }
    @Test fun `coordinates speed altitude and used count come from the same snapshot`() {
        val messages = snapshot(20)
        val gga = fields(messages.single { fields(it)[0] == "GPGGA" })
        assertEquals("3725.3200", gga[2]); assertEquals("N", gga[3])
        assertEquals("12205.0435", gga[4]); assertEquals("W", gga[5])
        assertEquals("13", gga[7]); assertEquals("123.5", gga[9])
        val rmc = fields(messages.single { fields(it)[0] == "GPRMC" })
        assertEquals("5.83", rmc[7]); assertEquals("90.0", rmc[8])
    }
    @Test fun `all checksums match and GSA has twelve satellite slots`() {
        val messages = snapshot(20)
        assertTrue(messages.isNotEmpty())
        for (message in messages) {
            val body = message.substringBefore('*').removePrefix("$")
            val checksum = body.fold(0) { acc, char -> acc xor char.code }
            assertEquals(String.format("%02X", checksum), message.substringAfter('*'))
        }
        val gsa = messages.filter { fields(it)[0].endsWith("GSA") }
        assertTrue(gsa.isNotEmpty()); assertTrue(gsa.all { fields(it).size == 18 })
    }

    @Test fun `NMEA rounding carries minutes across degree boundaries and coordinate limits`() {
        for ((latitude, longitude) in listOf(37.9999999 to -122.9999999, 89.9999999 to 179.9999999,
            -89.9999999 to -179.9999999)) {
            val sentence = buildGnssNmeaSnapshot(0, latitude, longitude, 0.0, 0.0, 0.0,
                listOf(NmeaSatellite(1, 1, 45f, 90f, 38f, true))).first { fields(it)[0] == "GPGGA" }
            val value = fields(sentence)
            val latitudeField = value[2]
            val longitudeField = value[4]
            assertTrue(latitudeField.substring(2).toDouble() < 60)
            assertTrue(longitudeField.substring(3).toDouble() < 60)
            assertEquals(if (kotlin.math.abs(latitude) > 89) "9000.0000" else "3800.0000", latitudeField)
            assertEquals(if (kotlin.math.abs(longitude) > 179) "18000.0000" else "12300.0000", longitudeField)
        }
    }
}
