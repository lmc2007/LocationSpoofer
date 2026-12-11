package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import android.location.GnssStatus
import com.vincenthzr.locationspoofer.xposed.LocationHooker
import com.vincenthzr.locationspoofer.xposed.diagnostics.HookStatus
import com.vincenthzr.locationspoofer.xposed.hooks.GnssFastMockEngine
import com.vincenthzr.locationspoofer.xposed.hooks.NmeaSatellite
import com.vincenthzr.locationspoofer.xposed.hooks.SystemHookUtils
import com.vincenthzr.locationspoofer.xposed.hooks.buildGnssNmeaSnapshot
import com.vincenthzr.locationspoofer.xposed.hooks.getCurrentSpoofedMotion
import com.vincenthzr.locationspoofer.xposed.hooks.invokeGnssListener
import com.vincenthzr.locationspoofer.xposed.utils.CallScope
import com.vincenthzr.locationspoofer.xposed.utils.RouteEngine
import com.vincenthzr.locationspoofer.xposed.utils.XposedBridge
import com.vincenthzr.locationspoofer.xposed.utils.XposedHelpers
import io.github.libxposed.api.XposedInterface
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.Timer
import java.util.TimerTask
import java.util.WeakHashMap
import java.util.function.Function

/** API37 GNSS/NMEA use the system's active registrations, AppOps and listener executor. */
internal class ColorOs17GnssDelivery(private val module: LocationHooker, private val loader: ClassLoader) : AutoCloseable {
    private val hooks = mutableListOf<XposedInterface.HookHandle>()
    private val internalDelivery = CallScope<Any>()
    private val gate = Any()
    private val started = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
    private var timer: Timer? = null
    @Volatile private var live = false
    private lateinit var statusProvider: Class<*>
    private lateinit var nmeaProvider: Class<*>
    private lateinit var operationType: Class<*>
    private lateinit var deliver: Method
    private lateinit var getIdentity: Method
    private lateinit var getUid: Method
    private lateinit var getPackage: Method
    private lateinit var noteOp: Method
    private lateinit var statusStarted: Method
    private lateinit var statusStopped: Method
    private lateinit var firstFix: Method
    private lateinit var statusChanged: Method
    private lateinit var nmeaReceived: Method
    private lateinit var getLocationService: Method
    private lateinit var managerField: java.lang.reflect.Field
    private lateinit var statusField: java.lang.reflect.Field
    private lateinit var nmeaField: java.lang.reflect.Field
    private lateinit var navigating: java.lang.reflect.Field
    private lateinit var statusOps: java.lang.reflect.Field
    private lateinit var nmeaOps: java.lang.reflect.Field

    fun install(): Boolean = try {
        statusProvider = Class.forName("com.android.server.location.gnss.GnssStatusProvider", false, loader)
        nmeaProvider = Class.forName("com.android.server.location.gnss.GnssNmeaProvider", false, loader)
        val multiplexer = Class.forName("com.android.server.location.listeners.ListenerMultiplexer", false, loader)
        val registration = Class.forName("com.android.server.location.gnss.GnssListenerMultiplexer\$GnssListenerRegistration", false, loader)
        val identity = Class.forName("android.location.util.identity.CallerIdentity", false, loader)
        val appOps = Class.forName("com.android.server.location.injector.AppOpsHelper", false, loader)
        val statusListener = Class.forName("android.location.IGnssStatusListener", false, loader)
        val nmeaListener = Class.forName("android.location.IGnssNmeaListener", false, loader)
        operationType = Class.forName("com.android.internal.listeners.ListenerExecutor\$ListenerOperation", false, loader)
        deliver = multiplexer.getDeclaredMethod("deliverToListeners", Function::class.java).accessible()
        val deliverOperation = multiplexer.getDeclaredMethod("deliverToListeners", operationType).accessible()
        getIdentity = registration.getDeclaredMethod("getIdentity").accessible()
        getUid = identity.getMethod("getUid").accessible()
        getPackage = identity.getMethod("getPackageName").accessible()
        noteOp = appOps.getMethod("noteOpNoThrow", Int::class.javaPrimitiveType, identity).accessible()
        statusStarted = statusListener.getMethod("onGnssStarted").accessible()
        statusStopped = statusListener.getMethod("onGnssStopped").accessible()
        firstFix = statusListener.getMethod("onFirstFix", Int::class.javaPrimitiveType).accessible()
        statusChanged = statusListener.getMethod("onSvStatusChanged", GnssStatus::class.java).accessible()
        nmeaReceived = nmeaListener.getMethod("onNmeaReceived", Long::class.javaPrimitiveType, String::class.java).accessible()
        navigating = statusProvider.getDeclaredField("mIsNavigating").apply { isAccessible = true }
        statusOps = statusProvider.getDeclaredField("mAppOpsHelper").apply { isAccessible = true }
        nmeaOps = nmeaProvider.getDeclaredField("mAppOpsHelper").apply { isAccessible = true }
        val location = Class.forName("com.android.server.location.LocationManagerService", false, loader)
        val manager = Class.forName("com.android.server.location.gnss.GnssManagerService", false, loader)
        managerField = location.getDeclaredField("mGnssManagerService").apply { isAccessible = true }
        statusField = manager.getDeclaredField("mGnssStatusProvider").apply { isAccessible = true }
        nmeaField = manager.getDeclaredField("mGnssNmeaProvider").apply { isAccessible = true }
        getLocationService = Class.forName("android.os.ServiceManager", false, loader).getDeclaredMethod("getService", String::class.java).accessible()
        // Resolve all fields, signatures and parcelable construction before filtering delivery.
        check(GnssFastMockEngine.getOrCreateSpoofedGnssStatus(loader, 20, false, null) is GnssStatus) {
            "GnssStatus construction unavailable"
        }
        hook(deliver) { chain ->
            val owner = chain.thisObject!!
            if (!owns(owner) || internalDelivery.current === owner) chain.proceed(chain.args.toTypedArray())
            else {
                @Suppress("UNCHECKED_CAST")
                val original = chain.args[0] as Function<Any, Any?>
                val filtered = Function<Any, Any?> { row ->
                    if (selected(row, module.readConfig())) null else original.apply(row)
                }
                chain.proceed(arrayOf(filtered))
            }
        }
        hook(deliverOperation) { chain ->
            val owner = chain.thisObject!!
            if (!owns(owner) || internalDelivery.current === owner) chain.proceed(chain.args.toTypedArray())
            else {
                val operation = chain.args[0]
                internalDelivery.withValue(owner) {
                    deliver.invoke(owner, Function<Any, Any?> { row ->
                        if (selected(row, module.readConfig())) null else operation
                    })
                }
                null
            }
        }
        val wrapper = Class.forName("com.android.server.location.gnss.GnssNmeaProvider\$GnssNmeaProviderWrapper", false, loader)
        for (type in listOf(statusProvider, nmeaProvider, wrapper)) {
            for (method in type.declaredMethods) check(module.deoptimize(method)) { "Cannot deoptimize $method" }
        }
        live = true
        timer = Timer("LocationSpoofer-ColorOS17-GNSS", true).apply {
            schedule(object : TimerTask() {
                override fun run() { guarded { tick() } }
            }, 0L, 1000L)
        }
        true
    } catch (error: Throwable) {
        HookStatus.error("ColorOS17/GNSS", error)
        close()
        false
    }

    private fun owns(owner: Any) = statusProvider.isInstance(owner) || nmeaProvider.isInstance(owner)

    private fun selected(row: Any, config: JSONObject?): Boolean {
        if (config == null || !config.optBoolean("active", false)) return false
        val caller = getIdentity.invoke(row)
        return SystemHookUtils.isTargetCaller(null, getPackage.invoke(caller) as String, config,
            getUid.invoke(caller) as Int, logMatches = false)
    }

    private fun tick() = synchronized(gate) {
        if (!live) return@synchronized
        val service = getLocationService.invoke(null, "location") ?: return@synchronized
        if (!managerField.declaringClass.isInstance(service)) return@synchronized
        val manager = managerField.get(service) ?: return@synchronized
        val config = module.readConfig()
        val motion = if (config?.optBoolean("active", false) == true) module.getCurrentSpoofedMotion("WGS-84") else null
        val snapshot = if (motion != null && config != null) GnssFastMockEngine.getOrCreateSpoofedGnssStatus(
            loader, config.optInt("satellite_count", 20), config.optBoolean("enable_jitter", true), null) as? GnssStatus else null
        val now = System.currentTimeMillis()
        val sentences = if (snapshot != null && motion != null && config != null) {
            val satellites = List(snapshot.satelliteCount) { i -> NmeaSatellite(snapshot.getConstellationType(i),
                snapshot.getSvid(i), snapshot.getElevationDegrees(i), snapshot.getAzimuthDegrees(i), snapshot.getCn0DbHz(i), snapshot.usedInFix(i)) }
            buildGnssNmeaSnapshot(now, motion.lat, motion.lng, RouteEngine.realisticAltitude(config),
                motion.speed.toDouble(), motion.bearing.toDouble(), satellites)
        } else emptyList()
        for (field in listOf(statusField, nmeaField)) {
            val owner = field.get(manager) ?: continue
            val isStatus = statusProvider.isInstance(owner)
            val operations = (if (isStatus) statusOps else nmeaOps).get(owner)
            internalDelivery.withValue(owner) {
                deliver.invoke(owner, Function<Any, Any?> { row ->
                    val enabled = snapshot != null && selected(row, module.readConfig()) &&
                        noteOp.invoke(operations, 1, getIdentity.invoke(row)) == true
                    if (!enabled) {
                        val wasStarted = started.remove(row) == true
                        if (isStatus && wasStarted && !navigating.getBoolean(owner)) {
                            operation { listener -> invokeGnssListener(statusStopped, listener) }
                        } else null
                    } else {
                        operation { listener ->
                            // The framework selected an active registration. Recheck config at execution.
                            if (live && selected(row, module.readConfig())) {
                                if (isStatus) {
                                    if (started.put(row, true) != true) {
                                        invokeGnssListener(statusStarted, listener)
                                        invokeGnssListener(firstFix, listener, 1000)
                                    }
                                    invokeGnssListener(statusChanged, listener, snapshot)
                                } else for (sentence in sentences) invokeGnssListener(nmeaReceived, listener, now, sentence)
                            }
                        }
                    }
                })
            }
        }
    }

    private fun operation(delivery: (Any) -> Unit): Any = Proxy.newProxyInstance(loader, arrayOf(operationType)) { proxy, method, args ->
        when (method.name) {
            "operate" -> {
                synchronized(gate) { if (live) delivery(requireNotNull(args?.get(0))) }
                null
            }
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.get(0)
            "toString" -> "ColorOS17 GNSS delivery"
            else -> null // ListenerOperation lifecycle callbacks have void default implementations.
        }
    }

    private fun hook(method: Method, block: (XposedInterface.Chain) -> Any?) {
        val installed = XposedHelpers.hookAllMethods(method.declaringClass, method.name) { chain, target ->
            if (live && target == method) block(chain) else chain.proceed(chain.args.toTypedArray())
        }
        check(installed.isNotEmpty()) { "Unable to hook $method" }
        hooks.addAll(installed)
    }

    private fun guarded(block: () -> Unit) {
        try { block() } catch (error: Throwable) {
            XposedBridge.logOpenCellIdEvery("ColorOS17/GNSS", "GNSS delivery failed: $error", 10000L)
        }
    }

    override fun close() = synchronized(gate) {
        live = false
        timer?.cancel()
        timer = null
        hooks.asReversed().forEach { handle -> runCatching { handle.unhook() } }
        hooks.clear()
        started.clear()
    }

    private fun Method.accessible() = apply { isAccessible = true }
}
