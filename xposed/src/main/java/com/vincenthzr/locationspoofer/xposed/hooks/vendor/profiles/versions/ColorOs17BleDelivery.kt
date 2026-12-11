package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import android.app.AppOpsManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.AttributionSource
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.RemoteException
import android.os.SystemClock
import android.os.UserHandle
import com.vincenthzr.locationspoofer.xposed.LocationHooker
import com.vincenthzr.locationspoofer.xposed.diagnostics.HookStatus
import com.vincenthzr.locationspoofer.xposed.hooks.SystemHookUtils
import com.vincenthzr.locationspoofer.xposed.hooks.vendor.SystemComponent
import com.vincenthzr.locationspoofer.xposed.hooks.network.buildScanRecordBytes
import com.vincenthzr.locationspoofer.xposed.hooks.network.createBluetoothDevice
import com.vincenthzr.locationspoofer.xposed.hooks.network.normalizeMacAddress
import com.vincenthzr.locationspoofer.xposed.utils.XposedBridge
import com.vincenthzr.locationspoofer.xposed.utils.CallScope
import io.github.libxposed.api.XposedInterface
import org.json.JSONObject
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Predicate

/** API37 ScanController adapter. It never registers, starts, resumes or grants a scan. */
internal class ColorOs17BleDelivery(private val module: LocationHooker, private val loader: ClassLoader) : AutoCloseable {
    private class Owner(val controller: Any, val manager: Any, val map: Any, val context: Context, val handler: Handler) {
        val queued = AtomicBoolean()
        val registered = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()) // scan thread only
        @Volatile var sessions = emptyList<Session>()
        lateinit var tick: Runnable
    }
    private class Session(val owner: Owner, val app: Any, val client: Any, val id: Int, val source: AttributionSource,
                          val callback: Any?, val intent: PendingIntent?, val settings: ScanSettings,
                          val batch: Boolean, val token: Long, val revision: String)
    private val state = ColorOs17BleState<ScanResult>(512, 30 * 60 * 1000L)
    private val owners = IdentityHashMap<Any, Owner>()
    private val retired = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val hooked = mutableSetOf<Executable>()
    private val callbackClasses = mutableSetOf<Class<*>>()
    private val reported = ConcurrentHashMap.newKeySet<String>()
    private val synthetic = ColorOs17BleScope()
    private val migration = CallScope<Any>()
    // Serializes close against a synthetic send; framework callbacks never wait while holding this lock.
    private val sendGate = Any()
    private lateinit var api: ColorOs17BleContract
    private lateinit var transport: ColorOs17BleDispatch
    private lateinit var scanType: Method
    private lateinit var parseRecord: Method
    private var timer: Timer? = null
    @Volatile private var live = true
    @Volatile private var ready = false

    @Synchronized fun install(): Boolean {
        if (ready) return true
        if (!live) return false
        return try {
            api = ColorOs17BleContract { Class.forName(it, false, loader) }
            transport = ColorOs17BleDispatch(api)
            scanType = ScanSettings::class.java.getDeclaredMethod("getScanType").apply { isAccessible = true }
            parseRecord = ScanRecord::class.java.getDeclaredMethod("parseFromBytes", ByteArray::class.java).apply { isAccessible = true }
            // Capture both future services and an existing service during module hot reload.
            for (constructor in api.controller.declaredConstructors) hook(constructor) { chain ->
                val result = chain.proceed(chain.args.toTypedArray())
                chain.thisObject?.let { safe("owner") { remember(it)?.let(::schedule) } }
                result
            }
            installRegistrationHooks()
            installDeliveryHooks()
            installLifecycleHooks()
            // These callers may have inlined the small Kotlin/Java functions hooked above.
            val callers = setOf("registerAndStartScan", "registerPiAndStartScan", "onScannerRegistered", "startScan",
                "dispatchStartScan", "dispatchPendingIntentStartScan", "onScanResultInternal", "onBatchScanReportsInternal",
                "onTrackAdvFoundLost", "deliverBatchScan", "sendBatchScanResults", "sendResultByPendingIntent", "stopScan",
                "unregisterScanner", "handleDeadScanClient", "flushPendingBatchResults", "cleanup", "stopAllScans")
            for (method in api.controller.declaredMethods.filter { it.name in callers }) {
                check(module.deoptimize(method)) { "Cannot deoptimize $method" }
            }
            val managerCallers = setOf("flushBatchScanResults", "handleFlushBatchResults", "flushBatchResults", "resetBatchScan",
                "handleStopScan", "stopScan", "startScan", "handleSuspendScan", "handleSuspendScans",
                "updateBatchScanToRegularScanClients", "updateRegularScanToBatchScanClients")
            for (method in api.manager.declaredMethods.filter { it.name in managerCallers }) {
                check(module.deoptimize(method)) { "Cannot deoptimize $method" }
            }
            ready = true
            HookStatus.classFound(SystemComponent.BLUETOOTH_SCAN_SERVICE, api.controller, "ColorOS17/BLE contract")
            timer = Timer("LocationSpoofer-ColorOS17-BLE", true).also { timer ->
                timer.schedule(object : TimerTask() {
                    override fun run() { if (live && ready) safe("schedule") { bootstrap(); ownerSnapshot().forEach(::schedule) } }
                }, 0, 250)
            }
            true
        } catch (error: Throwable) {
            diagnostic("install", error)
            close()
            false
        }
    }

    private fun installRegistrationHooks() {
        for (key in listOf("controller.registerAndStartScan", "controller.registerPiAndStartScan", "controller.onScannerRegistered")) hook(api.method(key)) { chain ->
            val owner = chain.thisObject?.let { safe("owner") { remember(it) } }
            val result = chain.proceed(chain.args.toTypedArray())
            if (owner != null) safe("registration") { refresh(owner) }
            result
        }
        for (key in listOf("map.addWithCallback", "map.addWithPendingIntent")) hook(api.method(key)) { chain ->
            val result = chain.proceed(chain.args.toTypedArray())
            val owner = ownerSnapshot().firstOrNull { it.map === chain.thisObject }
            if (result != null && owner != null) safe("register") {
                owner.registered.add(result)
                api.invoke("app.getCallback", result)?.let { ensureCallback(it.javaClass) }
                refresh(owner) // Pending/native-failed registrations cannot enter delivery here.
            }
            result
        }
        hook(api.method("manager.startScan")) { chain ->
            val result = chain.proceed(chain.args.toTypedArray())
            ownerForManager(chain.thisObject)?.let { owner -> safe("start") {
                val client=chain.args[0]
                if(activeClients(owner).any { it===client } && api.invoke("client.getStarted",client)==true) {
                    api.invoke("client.getApp",client)?.let { state.start(owner.controller,it) }
                }
                refresh(owner)
            } }
            result
        }
        hook(api.method("controller.dispatchStartScan")) { chain ->
            val result = chain.proceed(chain.args.toTypedArray())
            val owner = chain.thisObject?.let { remember(it) }
            val client = chain.args[1]
            if (owner != null && client != null) safe("oem-route") {
                val app = api.invoke("client.getApp", client)
                val source = app?.let { api.invoke("app.getSource", it) as? AttributionSource }
                val config = module.readConfig()
                if (app != null && source != null && config != null && selected(owner, app, source, config) &&
                    activeClients(owner).none { it === client } && queue(owner,"getSuspendedScanQueue").none { it === client }) {
                    diagnostic("oem-or-deferred-scan", IllegalStateException("Scan did not enter framework queues; sensorhub/deferred route remains untouched"))
                }
            }
            result
        }
    }

    private fun installDeliveryHooks() {
        // Observe owner/queues before a genuine result, but always run the shared platform loop.
        for (method in api.controller.declaredMethods.filter { it.name in setOf("onScanResultInternal","onBatchScanReportsInternal","onTrackAdvFoundLost") }) hook(method) { chain ->
            chain.thisObject?.let { controller -> safe("result-entry") { remember(controller)?.let(::refresh) } }
            chain.proceed(chain.args.toTypedArray())
        }
        hook(api.method("controller.sendResultsByPendingIntent")) { chain ->
            val syntheticAllowed=chain.thisObject?.let { owner -> chain.args[0]?.let { synthetic.intent(owner,it) } }
            if(syntheticAllowed!=null) return@hook if(syntheticAllowed) chain.proceed(chain.args.toTypedArray()) else null
            val session = ownerSnapshot().firstOrNull { it.controller === chain.thisObject }?.sessions
                ?.singleOrNull { it.intent == chain.args[0] }
            if (session != null && suppress(session)) null else chain.proceed(chain.args.toTypedArray())
        }
        // The inner method runs only after the OEM gate and membership checks, or an actual reset flush.
        hook(api.method("manager.flushBatchResults")) { chain ->
            val owner = ownerForManager(chain.thisObject)
            val recipients = if (owner == null) emptyList() else safe("flush-snapshot") {
                refresh(owner)
                val params = api.field("manager.mBatchScanParams").get(owner.manager)
                if (params == null) emptyList() else {
                    val full = api.invoke("params.getFullScanScannerId",params) as Int
                    val truncated = api.invoke("params.getTruncatedScanScannerId",params) as Int
                    owner.sessions.filter { ColorOs17BlePolicy.flushRecipient(it.batch,it.settings.scanResultType,it.id,full,truncated) }
                }
            }.orEmpty()
            val result = chain.proceed(chain.args.toTypedArray())
            if (ready && live) recipients.forEach { s -> sessionSafe(s,"flush-delivery") { flush(s) } }
            result
        }
    }

    private fun installLifecycleHooks() {
        for (name in listOf("updateBatchScanToRegularScanClients", "updateRegularScanToBatchScanClients")) {
            hook(api.method("manager.$name")) { chain ->
                migration.withValue(chain.thisObject) { chain.proceed(chain.args.toTypedArray()) }
            }
        }
        for (key in listOf("controller.stopScanId","controller.unregisterScanner","controller.stopScanIntent")) hook(api.method(key)) { chain ->
            val owner = ownerSnapshot().firstOrNull { it.controller === chain.thisObject }
            if (owner != null) safe("stop") {
                val app = if (key.endsWith("Intent")) api.invoke("map.getByPendingIntent",owner.map,chain.args[0])
                    else api.invoke("map.getById",owner.map,chain.args[0])
                if (app != null) stop(owner,app)
            }
            chain.proceed(chain.args.toTypedArray())
        }
        hook(api.method("manager.handleStopScan")) { chain ->
            val owner = ownerForManager(chain.thisObject)
            val app = safe("stop-client") { api.invoke("client.getApp", chain.args[0]) }
            if (owner == null || app == null) chain.proceed(chain.args.toTypedArray())
            else state.platformStop(owner.controller, app, migration.current === chain.thisObject) {
                chain.proceed(chain.args.toTypedArray())
            }.also { owner.sessions = owner.sessions.filterNot { it.app === app } }
        }
        for (key in listOf("map.removeId","map.removeUuid","map.clear")) hook(api.method(key)) { chain ->
            val forgotten=mutableListOf<Pair<Owner,Any>>()
            ownerSnapshot().firstOrNull { it.map === chain.thisObject }?.let { owner -> safe("unregister") {
                val apps = owner.registered.filter { app -> key == "map.clear" ||
                    (if(key.endsWith("Id")) api.invoke("app.getScannerId",app) else api.invoke("app.getUuid",app)) == chain.args[0] }
                apps.forEach { stop(owner,it); owner.registered.remove(it); forgotten+=owner to it }
            } }
            val result=chain.proceed(chain.args.toTypedArray())
            forgotten.forEach { (owner,app) -> state.start(owner.controller,app) }
            result
        }
        hook(api.method("controller.stopAllScans")) { chain ->
            ownerSnapshot().firstOrNull { it.controller === chain.thisObject }?.let { owner -> owner.registered.forEach { stop(owner,it) } }
            chain.proceed(chain.args.toTypedArray())
        }
        hook(api.method("controller.cleanup")) { chain ->
            chain.thisObject?.let(::retire)
            chain.proceed(chain.args.toTypedArray())
        }
        hook(api.method("manager.cleanup")) { chain ->
            ownerForManager(chain.thisObject)?.let { retire(it.controller) }
            chain.proceed(chain.args.toTypedArray())
        }
    }

    private fun hook(executable: Executable, intercept: (XposedInterface.Chain) -> Any?) {
        synchronized(handles) {
            check(live) { "BLE adapter is closed" }
            if (executable in hooked) return
            val handle = module.hook(executable).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? =
                    if (live) intercept(chain) else chain.proceed(chain.args.toTypedArray())
            })
            handles += handle; hooked += executable
            HookStatus.methodHooked(executable.declaringClass.name,executable.name,1)
        }
    }
    private fun ensureCallback(type: Class<*>) = synchronized(callbackClasses) {
        if (type !in callbackClasses) {
            val methods = listOf("onScanResult","onBatchScanResults","onFoundOrLost").map { name ->
                val declaration = api.method("callback.$name")
                type.getMethod(name,*declaration.parameterTypes).apply {
                    require(!Modifier.isAbstract(modifiers)) { "Abstract callback $this" }
                    isAccessible=true
                }
            }
            methods.forEach { method -> hook(method) { chain ->
                val syntheticAllowed=chain.thisObject?.let { synthetic.callback(it) }
                if(syntheticAllowed!=null) return@hook if(syntheticAllowed) chain.proceed(chain.args.toTypedArray()) else null
                val matches = ownerSnapshot().flatMap { it.sessions }.filter { it.callback === chain.thisObject }
                if (matches.size == 1 && suppress(matches.single())) null else chain.proceed(chain.args.toTypedArray())
            } }
            callbackClasses += type
        }
    }
    private fun suppress(s: Session): Boolean {
        if (!ready || !live || !state.has(s.token)) return false
        // On a config read failure keep an already-owned real-data sink closed; never invent a grant.
        val config = safe("filter-config") { module.readConfig() } ?: return true
        return safe("filter-target") { selected(s.owner,s.app,s.source,config) } ?: true
    }

    private fun remember(controller: Any): Owner? = synchronized(owners) {
        if (!live || controller in retired) return@synchronized null
        owners[controller] ?: Owner(controller,requireNotNull(api.field("controller.mScanManager").get(controller)),
            requireNotNull(api.field("controller.mScannerMap").get(controller)),api.field("controller.mAdapterService").get(controller) as Context,
            api.field("controller.mHandler").get(controller) as Handler).also { owner ->
            owner.tick = Runnable {
                try { if(live && ready) safe("tick") { tick(owner) } } finally { owner.queued.set(false) }
            }
            owners[controller]=owner
        }
    }
    private fun ownerForManager(manager: Any?): Owner? = manager?.let { remember(requireNotNull(api.field("manager.mScanController").get(it))) }
    private fun ownerSnapshot(): List<Owner> = synchronized(owners) { owners.values.toList() }
    private fun schedule(owner: Owner) {
        if (live && ready && owner.queued.compareAndSet(false,true) && !owner.handler.post(owner.tick)) owner.queued.set(false)
    }
    private fun bootstrap() {
        // Both fields are from the inspected AdapterService; no Binder registration is created.
        val service = api.field("adapter.sAdapterService").get(null) ?: return
        val controller = api.field("adapter.mScanController").get(service) ?: return
        remember(controller)
    }
    private fun queue(owner: Owner,name: String): List<Any> = (api.invoke("manager.$name",owner.manager) as Collection<*>).filterNotNull()
    private fun activeClients(owner: Owner): List<Any> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Any,Boolean>())
        return (queue(owner,"getRegularScanQueue")+queue(owner,"getBatchScanQueue")).filter { seen.add(it) }
    }
    private fun revision(config: JSONObject,settings: ScanSettings): String =
        ColorOs17BlePolicy.revision(config,
            "${settings.callbackType}:${settings.reportDelayMillis}:${settings.scanMode}:${settings.legacy}:${settings.phy}")

    private fun refresh(owner: Owner): List<Session> {
        if (!live || !ready) return emptyList()
        check(api.invoke("controller.isOnScanThread",owner.controller)==true) { "Queue access outside scan thread" }
        if (api.invoke("controller.isAvailable",owner.controller)!=true) { retire(owner.controller); return emptyList() }
        val config = module.readConfig() ?: run { owner.sessions.forEach { state.clearPayload(it.token) }; return emptyList() }
        val regular=queue(owner,"getRegularScanQueue"); val batch=queue(owner,"getBatchScanQueue")
        val all=activeClients(owner)
        state.retain(owner.controller,all)
        // Hot reload must include suspended and OEM-routed registrations when detecting shared callbacks.
        (api.invoke("map.getAllAppsIds",owner.map) as List<*>).forEach { id ->
            api.invoke("map.getById",owner.map,id)?.let(owner.registered::add)
        }
        all.forEach { api.invoke("client.getApp",it)?.let(owner.registered::add) }
        val callbacks = IdentityHashMap<Any,Int>()
        owner.registered.forEach { app -> api.invoke("app.getCallback",app)?.let { callbacks[it]=(callbacks[it]?:0)+1 } }
        val next=mutableListOf<Session>()
        for(client in all) safe("scan-admission") {
            val app=api.invoke("client.getApp",client) ?: return@safe
            fun reject() { revoke(owner,app) }
            val id=api.invoke("client.getScannerId",client) as Int
            val source=api.invoke("app.getSource",app) as AttributionSource
            if(api.invoke("map.getById",owner.map,id)!==app || api.invoke("app.getScannerId",app)!=id ||
                api.invoke("client.getStarted",client)!=true || api.invoke("client.getAppDied",client)==true ||
                api.invoke("client.isInternal",client)==true || api.invoke("app.getUid",app)!=source.uid ||
                api.invoke("client.getAppUid",client)!=source.uid || !selected(owner,app,source,config)) { reject(); return@safe }
            val cb=api.invoke("app.getCallback",app)
            val pi=api.invoke("app.getPendingIntent",app) as? PendingIntent
            if ((cb==null)==(pi==null) || (cb!=null && callbacks[cb]!=1)) {
                diagnostic("ambiguous-transport",IllegalStateException("Non-unique callback/PI ownership; scan left untouched")); reject(); return@safe
            }
            if (pi!=null && (pi.creatorUid!=source.uid || pi.creatorPackage!=source.packageName)) {
                diagnostic("delegated-pi",IllegalStateException("PI recipient differs from scan attribution; scan left untouched")); reject(); return@safe
            }
            if(cb!=null) ensureCallback(cb.javaClass)
            val settings=api.invoke("client.getSettings",client) as ScanSettings
            val mode=scanType.invoke(settings) as Int
            if(mode !in 0..2) { diagnostic("scan-type",IllegalStateException("Unsupported scanType=$mode")); reject(); return@safe }
            val inBatch=batch.any { it===client }
            if(inBatch && settings.scanResultType !in 0..1) { reject(); diagnostic("batch-type",IllegalStateException("Unknown batch result type")); return@safe }
            if(!inBatch && regular.none { it===client }) { reject(); return@safe }
            val rev=revision(config,settings)
            val token=state.bind(owner.controller,app,client,id,rev)
            if(token!=0L) next+=Session(owner,app,client,id,source,cb,pi,settings,inBatch,token,rev)
        }
        owner.sessions=next
        return next
    }

    @Suppress("DEPRECATION") // Same UID/package binding check used by the inspected framework.
    private fun selected(owner: Owner,app: Any,source: AttributionSource,config: JSONObject): Boolean {
        if(!config.optBoolean("active") || !config.optBoolean("mock_bluetooth",true)) return false
        val pkg=source.packageName ?: return false
        val packages=owner.context.packageManager.getPackagesForUid(source.uid)?.toSet().orEmpty()
        if(packages.any { it in SystemHookUtils.EXEMPT_PACKAGES }) return false
        if(!ColorOs17BlePolicy.target(source.uid,pkg,config.optBoolean("system_hook_global_mode"),
                SystemHookUtils.resolveTargetPackages(config),packages,api.invoke("app.isInternal",app)==true)) return false
        owner.context.getSystemService(AppOpsManager::class.java).checkPackage(source.uid,pkg)
        return true
    }
    private fun current(s: Session): Boolean {
        if(!live || !ready || !state.has(s.token) || api.invoke("controller.isAvailable",s.owner.controller)!=true) return false
        val config=module.readConfig() ?: return false
        if(!selected(s.owner,s.app,s.source,config) || revision(config,s.settings)!=s.revision) return false
        return api.invoke("map.getById",s.owner.map,s.id)===s.app && api.invoke("client.getApp",s.client)===s.app &&
            api.invoke("client.getAppUid",s.client)==s.source.uid && api.invoke("app.getSource",s.app)===s.source &&
            api.invoke("client.getSettings",s.client)===s.settings && api.invoke("client.getAppDied",s.client)!=true &&
            queue(s.owner,if(s.batch) "getBatchScanQueue" else "getRegularScanQueue").any { it===s.client }
    }
    private fun permitted(s: Session): Boolean {
        val ctx=s.owner.context; val source=s.source; val client=s.client
        if(api.invoke("permission.scan",null,ctx,source,"ColorOS17BLE","deliver")!=true) return false
        val platform=api.invoke("util.hasScanResultPermission",null,ctx,client)==true
        val disavowed=api.invoke("client.getHasDisavowedLocation",client)==true
        val nowDisavowed=disavowed && api.invoke("permission.disavowed",null,ctx,source,false)==true
        val exemptions=listOf("getHasNetworkSettingsPermission" to "android.permission.NETWORK_SETTINGS",
            "getHasNetworkSetupWizardPermission" to "android.permission.NETWORK_SETUP_WIZARD",
            "getHasScanWithoutLocationPermission" to "android.permission.RADIO_SCAN_WITHOUT_LOCATION")
        val cached=exemptions.filter { api.invoke("client.${it.first}",client)==true }
        val currentExempt=cached.any { ctx.checkPermission(it.second,-1,source.uid)==PackageManager.PERMISSION_GRANTED }
        val expectedUser=UserHandle.getUserHandleForUid(source.uid)
        val user=api.invoke("client.getUserHandle",client) as? UserHandle
        // A service-thread Binder identity is never used to create a location exemption.
        val location=if(nowDisavowed || currentExempt || user!=expectedUser) false else {
            val fine=api.invoke("permission.targetSdk",null,ctx,source,29)==true
            api.invoke(if(fine) "permission.fine" else "permission.coarseOrFine",null,ctx,source,expectedUser)==true
        }
        return ColorOs17BlePolicy.permitted(true,platform,disavowed,nowDisavowed,cached.isNotEmpty(),currentExempt,location)
    }
    @Suppress("UNCHECKED_CAST") private fun filtered(s: Session,values: List<ScanResult>): List<ScanResult> {
        val deny=api.field("controller.mLocationDenylistPredicate").get(s.owner.controller) as Predicate<ScanResult>
        val disavowed=api.invoke("client.getHasDisavowedLocation",s.client)==true
        return values.filter { result -> api.invoke("controller.matchesFilters",null,s.client,result)==true && (!disavowed || !deny.test(result)) }
    }
    private fun opportunisticCanObserve(s: Session): Boolean {
        if(s.settings.scanMode!=ScanSettings.SCAN_MODE_OPPORTUNISTIC) return true
        return queue(s.owner,if(s.batch) "getBatchScanQueue" else "getRegularScanQueue").any { client ->
            val settings=api.invoke("client.getSettings",client) as ScanSettings
            settings.scanMode!=ScanSettings.SCAN_MODE_OPPORTUNISTIC && (settings.phy==255 || settings.phy==1)
        }
    }
    private fun tick(owner: Owner) {
        val sessions=refresh(owner)
        val config=module.readConfig() ?: return
        val now=SystemClock.elapsedRealtime()
        for(s in sessions) sessionSafe(s,"sample") {
            if(!authorized(s) || !opportunisticCanObserve(s)) { state.clearPayload(s.token); return@sessionSafe }
            val values=filtered(s,fixtures(config,s.settings))
            if(s.batch) {
                values.forEach { state.buffer(s.token,it.device.address,it,now) }
            } else if(s.settings.callbackType==1 || s.settings.callbackType==8) {
                if(state.regularDue(s.token,now)) dispatch(s,values)
            } else {
                val sightings=api.invoke("util.onFoundOnLostSightings",null,s.settings) as Int
                val found=(api.invoke("util.onFoundOnLostTimeoutMillis",null,s.settings,true) as Int).toLong()
                val lost=(api.invoke("util.onFoundOnLostTimeoutMillis",null,s.settings,false) as Int).toLong()
                val changes=state.track(s.token,values.associateBy { it.device.address },now,sightings,found,lost)
                for((isFound,results) in listOf(true to changes.found,false to changes.lost)) {
                    val flag=if(isFound) 2 else 4
                    if(s.settings.callbackType and flag!=0) dispatch(s,results,isFound)
                }
            }
        }
    }
    private fun flush(s: Session) {
        if(!authorized(s)) return
        val values=filtered(s,state.drain(s.token,SystemClock.elapsedRealtime()))
        if(values.isEmpty()) return
        if(s.settings.scanResultType==0) dispatch(s,values)
        else {
            val empty=parseRecord.invoke(null,ByteArray(0)) as ScanRecord
            @Suppress("DEPRECATION") // The firmware's truncated path uses this exact legacy representation.
            val truncated=values.map { ScanResult(it.device,empty,it.rssi,it.timestampNanos) }
            dispatch(s,truncated)
        }
    }
    private fun dispatch(s: Session,values: List<ScanResult>,found: Boolean?=null) = synchronized(sendGate) {
        if(!authorized(s)) return@synchronized
        try { synthetic.run(s.owner.controller,s.callback,s.intent,{authorized(s)}) {
            transport.send(s.owner.controller,s.app,s.client,s.callback,s.intent,values,s.batch,s.settings.scanResultType==1,found) {
                authorized(s)
            }
        } }
        catch(error:Throwable) {
            if(error is RemoteException || error is PendingIntent.CanceledException) {
                revoke(s.owner,s.app)
                api.invoke("controller.handleDeadScanClient",s.owner.controller,s.client)
            } else throw error
        }
    }

    private fun fixtures(config: JSONObject,settings: ScanSettings): List<ScanResult> {
        // Configured fixtures are legacy 1M advertisements. They cannot satisfy a coded-PHY-only scan.
        if(settings.phy!=255 && settings.phy!=1) return emptyList()
        val entries=config.optJSONArray("bluetooth_json") ?: return emptyList()
        val type=scanType.invoke(settings) as Int
        val ctor=ScanResult::class.java.getConstructor(android.bluetooth.BluetoothDevice::class.java,
            Integer.TYPE,Integer.TYPE,Integer.TYPE,Integer.TYPE,Integer.TYPE,Integer.TYPE,Integer.TYPE,ScanRecord::class.java,java.lang.Long.TYPE)
        return (0 until entries.length().coerceAtMost(200)).mapNotNull { index -> safe("fixture") {
            val data=entries.optJSONObject(index) ?: return@safe null
            val address=normalizeMacAddress(data.optString("address"))
            if(!BluetoothAdapter.checkBluetoothAddress(address)) return@safe null
            val device=createBluetoothDevice(loader,address) ?: return@safe null
            val bytes=buildScanRecordBytes(data.optString("name"),data.optString("scanRecordHex",data.optString("rawBytes")),address)
            val record=parseRecord.invoke(null,bytes)
            ctor.newInstance(device,if(type==1) 0x13 else 0x1B,1,0,255,127,data.optInt("rssi",-65).coerceIn(-127,20),0,record,SystemClock.elapsedRealtimeNanos()) as ScanResult
        } }.distinctBy { it.device.address }
    }
    private fun revoke(owner: Owner,app: Any) { state.remove(owner.controller,app); owner.sessions=owner.sessions.filterNot { it.app===app } }
    private fun stop(owner: Owner,app: Any) { state.stop(owner.controller,app); owner.sessions=owner.sessions.filterNot { it.app===app } }
    private fun retire(controller: Any) {
        val owner=synchronized(owners) { retired.add(controller); owners.remove(controller) } ?: return
        owner.handler.removeCallbacks(owner.tick); owner.queued.set(false)
        state.removeOwner(controller); owner.sessions=emptyList()
    }
    private fun diagnostic(key: String,error: Throwable) {
        if(reported.add(key)) HookStatus.error("ColorOS17/BLE/$key",error)
        XposedBridge.logOpenCellIdEvery("ColorOS17/BLE/$key","[ColorOS17/BLE] $key: $error",10_000L)
    }
    private fun <T> safe(key: String,block: () -> T): T? = try { block() } catch(error:Throwable) { diagnostic(key,error); null }
    private fun authorized(s: Session): Boolean {
        val allowed=try { current(s) && permitted(s) } catch(error:Throwable) { diagnostic("permission",error); false }
        if(!allowed) state.clearPayload(s.token)
        return allowed
    }
    private fun sessionSafe(s: Session,key: String,block: () -> Unit) {
        try { block() } catch(error:Throwable) { state.clearPayload(s.token); diagnostic(key,error) }
    }
    override fun close() {
        synchronized(sendGate) { ready=false; live=false; state.close() }
        timer?.cancel(); timer=null
        ownerSnapshot().forEach { it.handler.removeCallbacks(it.tick); it.queued.set(false); it.sessions=emptyList() }
        synchronized(owners) { owners.clear(); retired.clear() }
        synchronized(handles) { handles.asReversed().forEach { runCatching { it.unhook() } }; handles.clear(); hooked.clear() }
        synchronized(callbackClasses) { callbackClasses.clear() }
    }
}
