package com.vincenthzr.locationspoofer.data.route

import com.vincenthzr.locationspoofer.utils.CoordinateUtils.LatLng
import com.vincenthzr.locationspoofer.utils.GeoMath
import org.json.JSONArray
import org.json.JSONObject

/**
 * 录制真实路线时"顺手"扫到的一处环境指纹（WiFi / 基站 / 蓝牙）。
 *
 * 三个 JSON 字符串原样来自 [com.vincenthzr.locationspoofer.utils.EnvironmentScanner]，
 * 结构与本项目其它采集路径完全一致，因此可以直接喂给同一套写库逻辑
 * （`saveEnvironmentData`），不需要任何转换 —— 避免第二套解析实现悄悄跑偏。
 *
 * 坐标一律 GCJ-02，与录制出来的轨迹、与注入端模拟同一套坐标系。
 */
data class EnvironmentSample(
    val lat: Double,
    val lng: Double,
    val wifiJson: String,
    val cellJson: String,
    val bluetoothJson: String,
    val timestamp: Long
)

/**
 * 录制过程中的环境采样节流（纯计算，不碰 Android API，便于单测）。
 *
 * 为什么不"扫一次存一条"：
 * 1. **原地重复扫**：等红灯、系鞋带时人会停住，10 秒一轮的扫描会把同一处连扫十几遍。
 *    同一处存多份除了浪费空间没有任何信息增益（匹配时按距离取最近 3 个，重复项还会挤掉别处）。
 * 2. **空样本**：飞行模式 / 权限缺失 / 扫描被系统限流时，扫出来是空的（`{}` / `[]`）。
 *    这种样本存下去**有害**：模拟时它同样会参与"最近 3 个"的竞争，把真正有指纹的样本挤掉，
 *    结果就是"这一片环境没数据"。所以宁可丢掉。
 * 3. **上限**：每份样本是几 KB 的 JSON，长距离录制必须封顶，否则内存吃不消。
 *
 * 注意：这里只做"要不要留"，不做写库 —— 落库统一在用户**保存**路线时一次性完成，
 * 这样中途放弃录制不会在环境库里留下垃圾数据（既有的"路线采集"是边采边落库，放弃就留垃圾）。
 */
class RouteEnvironmentSampler(
    /** 与上一个已采纳样本的间距小于这个值就不再采（米） */
    private val minSpacingM: Double = DEFAULT_MIN_SPACING_M,
    /** 样本数上限 */
    private val maxSamples: Int = DEFAULT_MAX_SAMPLES
) {

    companion object {
        /**
         * 12 米：走路 10 秒约 14 米，正好让节流"贴在扫描周期上"而不是额外丢信息；
         * 同时大于覆盖走廊（50 米半宽）里"最近 3 个样本"该有的粒度。
         */
        const val DEFAULT_MIN_SPACING_M = 12.0

        /** 400 处 ≈ 按 10 秒一轮算 66 分钟；每处约几 KB，封顶约 2 MB 内存 */
        const val DEFAULT_MAX_SAMPLES = 400
    }

    private val mutableSamples = ArrayList<EnvironmentSample>()

    val samples: List<EnvironmentSample> get() = mutableSamples

    val size: Int get() = mutableSamples.size

    /** 是否因为触顶而丢弃过样本；界面据此提示"环境数据只记了前一段" */
    var truncated: Boolean = false
        private set

    /**
     * 尝试采纳一处环境样本。
     *
     * @return true 表示这处样本被保留
     */
    fun add(sample: EnvironmentSample): Boolean {
        if (!sample.lat.isFinite() || !sample.lng.isFinite()) return false
        if (sample.lat == 0.0 && sample.lng == 0.0) return false
        if (!sample.hasAnyFingerprint()) return false

        val last = mutableSamples.lastOrNull()
        if (last != null &&
            GeoMath.distance(LatLng(last.lat, last.lng), LatLng(sample.lat, sample.lng)) < minSpacingM
        ) {
            return false
        }

        if (mutableSamples.size >= maxSamples) {
            truncated = true
            return false
        }

        mutableSamples += sample
        return true
    }

    fun snapshot(): List<EnvironmentSample> = ArrayList(mutableSamples)

    fun clear() {
        mutableSamples.clear()
        truncated = false
    }
}

/**
 * 三路里至少有一路真的扫到了东西。
 *
 * 键名与 [com.vincenthzr.locationspoofer.utils.EnvironmentScanner.scanWifi] 的输出保持一致：
 * 周边热点列表在 `nearbyWifi`（`isConnected` 单独为 true 不算指纹，它只表示"连着某个网"，
 * 不提供可用于模拟的周边热点列表）；基站与蓝牙看数组长度。
 * 任何一路解析失败都按"这一路没数据"处理 —— 宁可少存一处，也不要存一处空洞。
 */
internal fun EnvironmentSample.hasAnyFingerprint(): Boolean =
    hasWifiFingerprint(wifiJson) || hasArrayEntries(cellJson) || hasArrayEntries(bluetoothJson)

private fun hasWifiFingerprint(json: String): Boolean {
    if (json.isBlank() || json == "{}") return false
    return runCatching {
        val obj = JSONObject(json)
        if (!obj.isNull("connectedWifi") && obj.has("connectedWifi")) return@runCatching true
        val nearby = obj.optJSONArray("nearbyWifi") ?: return@runCatching false
        nearby.length() > 0
    }.getOrDefault(false)
}

private fun hasArrayEntries(json: String): Boolean {
    if (json.isBlank() || json == "[]") return false
    return runCatching { (JSONArray(json).length()) > 0 }.getOrDefault(false)
}
