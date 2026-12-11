package com.vincenthzr.locationspoofer.xposed.hooks

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil

internal data class NmeaSatellite(val constellation: Int, val svid: Int, val elevation: Float,
    val azimuth: Float, val cn0: Float, val used: Boolean)

/** NMEA fields share the exact satellite snapshot sent through GnssStatus. */
internal fun buildGnssNmeaSnapshot(timestampMs: Long, latitude: Double, longitude: Double,
    altitude: Double, speedMs: Double, bearing: Double, satellites: List<NmeaSatellite>): List<String> {
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = timestampMs }
    fun format(pattern: String, vararg values: Any) = String.format(Locale.US, pattern, *values)
    val time = format("%02d%02d%02d.00", calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), calendar.get(Calendar.SECOND))
    val date = format("%02d%02d%02d", calendar.get(Calendar.DAY_OF_MONTH), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.YEAR) % 100)
    fun coordinate(value: Double, latitudeAxis: Boolean): String {
        val minuteUnits = BigDecimal.valueOf(abs(value)).multiply(BigDecimal.valueOf(600_000L))
            .setScale(0, RoundingMode.HALF_UP).toLong()
        val degrees = minuteUnits / 600_000L
        val minutes = (minuteUnits % 600_000L) / 10_000.0
        return format(if (latitudeAxis) "%02d%07.4f" else "%03d%07.4f", degrees, minutes)
    }
    fun talker(constellation: Int) = when (constellation) { 3 -> "GL"; 5 -> "BD"; 6 -> "GA"; else -> "GP" }
    fun identifier(satellite: NmeaSatellite): Int = when (satellite.constellation) {
        3 -> satellite.svid + 64
        5 -> satellite.svid + 200
        else -> satellite.svid
    }
    val lat = coordinate(latitude, true)
    val lng = coordinate(longitude, false)
    val north = if (latitude >= 0) "N" else "S"
    val east = if (longitude >= 0) "E" else "W"
    val used = satellites.count { it.used }
    val sentences = mutableListOf(
        "GPRMC,$time,A,$lat,$north,$lng,$east,${format("%.2f", speedMs.coerceAtLeast(0.0) * 1.943844)},${format("%.1f", bearing)},$date,,,A",
        "GPGGA,$time,$lat,$north,$lng,$east,1,$used,0.8,${format("%.1f", altitude)},M,0.0,M,,"
    )
    for ((prefix, group) in satellites.groupBy { talker(it.constellation) }) {
        val ids = group.filter { it.used }.take(12).map { format("%02d", identifier(it)) }
        val slots = ids + List(12 - ids.size) { "" }
        sentences += (listOf(prefix + "GSA", "A", if (used >= 4) "3" else "2") + slots + listOf("1.2", "0.8", "0.9")).joinToString(",")
        val pages = ceil(group.size / 4.0).toInt()
        group.chunked(4).forEachIndexed { index, page ->
            val fields = mutableListOf(prefix + "GSV", pages.toString(), (index + 1).toString(), format("%02d", group.size))
            for (satellite in page) {
                fields += listOf(format("%02d", identifier(satellite)), format("%02d", satellite.elevation.toInt()),
                    format("%03d", satellite.azimuth.toInt()), format("%02d", satellite.cn0.toInt()))
            }
            sentences += fields.joinToString(",")
        }
    }
    return sentences.map { body ->
        val checksum = body.fold(0) { value, char -> value xor char.code }
        "$" + body + "*" + format("%02X", checksum)
    }
}
