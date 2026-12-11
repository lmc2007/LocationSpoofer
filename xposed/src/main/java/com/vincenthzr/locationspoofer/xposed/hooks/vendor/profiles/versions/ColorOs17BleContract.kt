package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Exact API37 APK contracts, resolved completely before any hook can suppress a result. */
internal class ColorOs17BleContract(resolve: (String) -> Class<*>) {
    val controller = resolve("com.android.bluetooth.le_scan.ScanController")
    val manager = resolve("com.android.bluetooth.le_scan.ScanManager")
    val map = resolve("com.android.bluetooth.le_scan.ScannerMap")
    val app = resolve("com.android.bluetooth.le_scan.ScannerApp")
    val client = resolve("com.android.bluetooth.le_scan.ScanClient")
    val adapter = resolve("com.android.bluetooth.btservice.AdapterService")
    val callback = resolve("android.bluetooth.le.IScannerCallback")
    private val methods = linkedMapOf<String, Method>()
    private val fields = linkedMapOf<String, Field>()
    init {
        val util = resolve("com.android.bluetooth.le_scan.ScanUtil")
        val permission = resolve("com.android.bluetooth.Util")
        val params = resolve("com.android.bluetooth.le_scan.BatchScanParams")
        val source = resolve("android.content.AttributionSource")
        val settings = resolve("android.bluetooth.le.ScanSettings")
        val result = resolve("android.bluetooth.le.ScanResult")
        val intent = resolve("android.app.PendingIntent")
        val work = resolve("android.os.WorkSource")
        val user = resolve("android.os.UserHandle")
        val context = resolve("android.content.Context")
        val handler = resolve("android.os.Handler")
        val i = Integer.TYPE; val b = java.lang.Boolean.TYPE; val v = Void.TYPE
        val list = List::class.java; val set = Set::class.java; val string = String::class.java
        fun m(key: String, owner: Class<*>, name: String, returns: Class<*>, static: Boolean = false, vararg args: Class<*>) {
            val method = owner.getDeclaredMethod(name, *args)
            require(method.returnType == returns && Modifier.isStatic(method.modifiers) == static) { "Incompatible $key: $method" }
            method.isAccessible = true; methods[key] = method
        }
        fun f(key: String, owner: Class<*>, name: String, type: Class<*>, static: Boolean = false) {
            val field = owner.getDeclaredField(name)
            require(field.type == type && Modifier.isStatic(field.modifiers) == static) { "Incompatible $key: $field" }
            field.isAccessible = true; fields[key] = field
        }
        f("adapter.sAdapterService",adapter,"sAdapterService",adapter,true)
        f("adapter.mScanController",adapter,"mScanController",controller)
        f("controller.mScannerMap",controller,"mScannerMap",map)
        f("controller.mScanManager",controller,"mScanManager",manager)
        f("controller.mAdapterService",controller,"mAdapterService",adapter)
        f("controller.mHandler",controller,"mHandler",handler)
        f("controller.mLocationDenylistPredicate",controller,"mLocationDenylistPredicate",java.util.function.Predicate::class.java)
        f("manager.mScanController",manager,"mScanController",controller)
        f("manager.mHandler",manager,"mHandler",handler)
        f("manager.mBatchScanParams",manager,"mBatchScanParams",params)
        m("map.addWithCallback",map,"addWithCallback",app,false,source,work,callback,settings,list,b)
        m("map.addWithPendingIntent",map,"addWithPendingIntent",app,false,source,intent,settings,list)
        m("map.getById",map,"getById",app,false,i)
        m("map.getAllAppsIds",map,"getAllAppsIds",list)
        m("map.getByPendingIntent",map,"getByPendingIntent",app,false,intent)
        m("map.removeId",map,"remove",v,false,i)
        m("map.removeUuid",map,"remove",v,false,java.util.UUID::class.java)
        m("map.clear",map,"clear",v)
        m("controller.registerAndStartScan",controller,"registerAndStartScan",v,false,callback,work,source,b,settings,list)
        m("controller.registerPiAndStartScan",controller,"registerPiAndStartScan",v,false,intent,settings,list,source)
        m("controller.onScannerRegistered",controller,"onScannerRegistered",v,false,i,i,java.util.UUID::class.java)
        m("controller.dispatchStartScan",controller,"dispatchStartScan",v,false,app,client)
        m("controller.sendBatchScanResults",controller,"sendBatchScanResults",v,false,app,client,list)
        m("controller.sendResultsByPendingIntent",controller,"sendResultsByPendingIntent",v,false,intent,list,i)
        m("controller.sendResultByPendingIntent",controller,"sendResultByPendingIntent",v,false,intent,result,i,client)
        m("controller.handleDeadScanClient",controller,"handleDeadScanClient",v,false,client)
        m("controller.matchesFilters",controller,"matchesFilters",b,true,client,result)
        m("controller.matchesFiltersAddress",controller,"matchesFilters",b,true,client,result,string)
        m("controller.stopScanId",controller,"stopScan",v,false,i)
        m("controller.stopScanIntent",controller,"stopScan",v,false,intent)
        m("controller.unregisterScanner",controller,"unregisterScanner",v,false,i)
        m("controller.flushPendingBatchResults",controller,"flushPendingBatchResults",v,false,i)
        for (name in listOf("cleanup","stopAllScans")) m("controller.$name",controller,name,v)
        for (name in listOf("isAvailable","isOnScanThread")) m("controller.$name",controller,name,b)
        for (name in listOf("getRegularScanQueue","getBatchScanQueue","getSuspendedScanQueue")) m("manager.$name",manager,name,set)
        for (name in listOf("startScan","handleStopScan","flushBatchScanResults","handleFlushBatchResults","flushBatchResults")) m("manager.$name",manager,name,v,false,client)
        m("manager.stopScan",manager,"stopScan",v,false,i)
        m("manager.cleanup",manager,"cleanup",v)
        for (name in listOf("updateBatchScanToRegularScanClients", "updateRegularScanToBatchScanClients"))
            m("manager.$name",manager,name,v)
        for (name in listOf("getFullScanScannerId","getTruncatedScanScannerId")) m("params.$name",params,name,i)
        m("app.getSource",app,"getSource",source)
        m("app.getCallback",app,"getCallback",callback)
        m("app.getPendingIntent",app,"getPendingIntent",intent)
        m("app.getUuid",app,"getUuid",java.util.UUID::class.java)
        for (name in listOf("getUid","getScannerId")) m("app.$name",app,name,i)
        m("app.isInternal",app,"isInternal",b)
        m("client.getApp",client,"getApp",app)
        m("client.getSettings",client,"getSettings",settings)
        m("client.getUserHandle",client,"getUserHandle",user)
        for(name in listOf("getScannerId","getAppUid")) m("client.$name",client,name,i)
        for(name in listOf("getStarted","getAppDied","isInternal","getHasDisavowedLocation","getHasNetworkSettingsPermission","getHasNetworkSetupWizardPermission","getHasScanWithoutLocationPermission")) m("client.$name",client,name,b)
        m("util.hasScanResultPermission",util,"hasScanResultPermission",b,true,adapter,client)
        m("util.isAutoBatchScanClientEnabled",util,"isAutoBatchScanClientEnabled",b,true,client)
        m("util.onFoundOnLostSightings",util,"onFoundOnLostSightings",i,true,settings)
        m("util.onFoundOnLostTimeoutMillis",util,"onFoundOnLostTimeoutMillis",i,true,settings,b)
        m("permission.scan",permission,"enforceScanPermissionForDataDelivery",b,true,context,source,string,string)
        m("permission.targetSdk",permission,"checkCallerTargetSdk",b,true,context,source,i)
        m("permission.fine",permission,"checkCallerHasFineLocation",b,true,context,source,user)
        m("permission.coarseOrFine",permission,"checkCallerHasCoarseOrFineLocation",b,true,context,source,user)
        m("permission.disavowed",permission,"hasDisavowedLocationForScan",b,true,context,source,b)
        m("callback.onScanResult",callback,"onScanResult",v,false,result)
        m("callback.onBatchScanResults",callback,"onBatchScanResults",v,false,list)
        m("callback.onFoundOrLost",callback,"onFoundOrLost",v,false,b,result)
    }
    fun method(key: String): Method = methods.getValue(key)
    fun field(key: String): Field = fields.getValue(key)
    fun invoke(key: String, receiver: Any?, vararg args: Any?): Any? = try {
        method(key).invoke(receiver, *args)
    } catch(e: InvocationTargetException) { throw e.targetException }
}
