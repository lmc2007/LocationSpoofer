@file:Suppress("UNUSED_PARAMETER")
package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import android.bluetooth.le.ScanSettings
import android.content.AttributionSource
import android.content.Context
import android.os.Handler
import android.os.UserHandle
import android.os.WorkSource
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.UUID
import java.util.function.Predicate

// JVM surfaces transcribed from the APK. Bodies intentionally do not emulate Android behavior.
// These two opaque SDK values are substituted by the resolver so no Android stub constructor runs.
class ColorOs17BleResultFixture(val address:String)
class ColorOs17BleIntentFixture
private typealias ScanResult = ColorOs17BleResultFixture
private typealias PendingIntent = ColorOs17BleIntentFixture
interface ColorOs17BleCallbackFixture {
    fun onScanResult(result:ScanResult)
    fun onBatchScanResults(results:List<ScanResult>)
    fun onFoundOrLost(found:Boolean,result:ScanResult)
}
class ColorOs17BleAdapterFixture {
    private var mScanController:ColorOs17BleControllerFixture?=null
    companion object { @JvmField var sAdapterService:ColorOs17BleAdapterFixture?=null }
}
class ColorOs17BleStatsFixture
class ColorOs17BleAppFixture {
    fun getSource():AttributionSource = error("signature only")
    fun getUid():Int = 10123
    fun getScannerId():Int = 7
    fun getUuid():UUID = error("signature only")
    fun getCallback():ColorOs17BleCallbackFixture? = null
    fun getPendingIntent():PendingIntent? = null
    fun isInternal():Boolean = false
}
class ColorOs17BleClientFixture {
    fun getApp():ColorOs17BleAppFixture = error("signature only")
    fun getAppUid():Int = 10123
    fun getScannerId():Int = 7
    fun getSettings():ScanSettings = error("signature only")
    fun getStarted():Boolean = true
    fun getAppDied():Boolean = false
    fun getUserHandle():UserHandle = error("signature only")
    fun getHasDisavowedLocation():Boolean = false
    fun getHasNetworkSettingsPermission():Boolean = false
    fun getHasNetworkSetupWizardPermission():Boolean = false
    fun getHasScanWithoutLocationPermission():Boolean = false
    fun isInternal():Boolean = false
}
class ColorOs17BleMapFixture {
    fun getAllAppsIds():List<Int> = emptyList()
    fun addWithCallback(source:AttributionSource,work:WorkSource?,callback:ColorOs17BleCallbackFixture,settings:ScanSettings,filters:List<*>,internal:Boolean):ColorOs17BleAppFixture = error("signature only")
    fun addWithPendingIntent(source:AttributionSource,intent:PendingIntent,settings:ScanSettings,filters:List<*>):ColorOs17BleAppFixture = error("signature only")
    fun getById(id:Int):ColorOs17BleAppFixture? = null
    fun getByPendingIntent(pi:PendingIntent):ColorOs17BleAppFixture? = null
    fun remove(id:Int) {}
    fun remove(uuid:UUID) {}
    fun clear() {}
}
class ColorOs17BleParamsFixture {
    fun getFullScanScannerId():Int = 7
    fun getTruncatedScanScannerId():Int = -1
}
class ColorOs17BleManagerFixture {
    private lateinit var mScanController:ColorOs17BleControllerFixture
    private lateinit var mHandler:Handler
    private var mBatchScanParams:ColorOs17BleParamsFixture? = null
    fun getRegularScanQueue():Set<ColorOs17BleClientFixture> = emptySet()
    fun getBatchScanQueue():Set<ColorOs17BleClientFixture> = emptySet()
    fun getSuspendedScanQueue():Set<ColorOs17BleClientFixture> = emptySet()
    fun startScan(client:ColorOs17BleClientFixture) {}
    fun stopScan(id:Int) {}
    private fun handleStopScan(client:ColorOs17BleClientFixture) {}
    fun flushBatchScanResults(client:ColorOs17BleClientFixture) {}
    private fun handleFlushBatchResults(client:ColorOs17BleClientFixture) {}
    private fun flushBatchResults(client:ColorOs17BleClientFixture) {}
    private fun updateBatchScanToRegularScanClients() {}
    private fun updateRegularScanToBatchScanClients() {}
    fun cleanup() {}
}
class ColorOs17BleControllerFixture {
    val deliveries=mutableListOf<Triple<String,Any?,Any?>>()
    private lateinit var mScannerMap:ColorOs17BleMapFixture
    private lateinit var mScanManager:ColorOs17BleManagerFixture
    private lateinit var mAdapterService:ColorOs17BleAdapterFixture
    private lateinit var mHandler:Handler
    private lateinit var mLocationDenylistPredicate:Predicate<ScanResult>
    fun isAvailable():Boolean = true
    fun isOnScanThread():Boolean = true
    fun registerAndStartScan(cb:ColorOs17BleCallbackFixture,work:WorkSource?,source:AttributionSource,privileged:Boolean,settings:ScanSettings,filters:List<*>) {}
    fun registerPiAndStartScan(pi:PendingIntent,settings:ScanSettings,filters:List<*>,source:AttributionSource) {}
    fun onScannerRegistered(status:Int,id:Int,uuid:UUID) {}
    private fun dispatchStartScan(app:ColorOs17BleAppFixture,client:ColorOs17BleClientFixture) {}
    private fun sendBatchScanResults(app:ColorOs17BleAppFixture,client:ColorOs17BleClientFixture,results:List<*>) { deliveries+=Triple("batch",results,client) }
    private fun sendResultsByPendingIntent(pi:PendingIntent,results:List<*>,type:Int) { deliveries+=Triple("pi:$type",results,pi) }
    private fun sendResultByPendingIntent(pi:PendingIntent,result:ScanResult,type:Int,client:ColorOs17BleClientFixture) { deliveries+=Triple("pi-one:$type",result,client) }
    private fun handleDeadScanClient(client:ColorOs17BleClientFixture) {}
    fun flushPendingBatchResults(id:Int) {}
    fun stopScan(id:Int) {}
    fun stopScan(pi:PendingIntent) {}
    fun unregisterScanner(id:Int) {}
    fun stopAllScans() {}
    fun cleanup() {}
    companion object {
        @JvmStatic fun matchesFilters(client:ColorOs17BleClientFixture,result:ScanResult):Boolean = false
        @JvmStatic fun matchesFilters(client:ColorOs17BleClientFixture,result:ScanResult,original:String?):Boolean = false
    }
}
class ColorOs17BleUtilFixture {
    companion object {
        @JvmStatic fun hasScanResultPermission(service:ColorOs17BleAdapterFixture,client:ColorOs17BleClientFixture):Boolean = false
        @JvmStatic fun isAutoBatchScanClientEnabled(client:ColorOs17BleClientFixture):Boolean = false
        @JvmStatic fun onFoundOnLostSightings(settings:ScanSettings):Int = 1
        @JvmStatic fun onFoundOnLostTimeoutMillis(settings:ScanSettings,found:Boolean):Int = 500
    }
}
class ColorOs17BleWrongUtilFixture {
    fun hasScanResultPermission(service:ColorOs17BleAdapterFixture,client:ColorOs17BleClientFixture):Boolean = true
}
class ColorOs17BlePermissionsFixture {
    companion object {
        @JvmStatic fun enforceScanPermissionForDataDelivery(context:Context,source:AttributionSource,tag:String,method:String):Boolean = false
        @JvmStatic fun checkCallerTargetSdk(context:Context,source:AttributionSource,sdk:Int):Boolean = true
        @JvmStatic fun checkCallerHasFineLocation(context:Context,source:AttributionSource,user:UserHandle):Boolean = false
        @JvmStatic fun checkCallerHasCoarseOrFineLocation(context:Context,source:AttributionSource,user:UserHandle):Boolean = false
        @JvmStatic fun hasDisavowedLocationForScan(context:Context,source:AttributionSource,test:Boolean):Boolean = false
    }
}

class ColorOs17BleContractTest {
    internal fun contract(wrongUtil:Boolean=false):Any {
        val types=mapOf(
            "ScanController" to ColorOs17BleControllerFixture::class.java,"ScanManager" to ColorOs17BleManagerFixture::class.java,
            "ScannerMap" to ColorOs17BleMapFixture::class.java,"ScannerApp" to ColorOs17BleAppFixture::class.java,
            "ScanClient" to ColorOs17BleClientFixture::class.java,"BatchScanParams" to ColorOs17BleParamsFixture::class.java,
            "ScanUtil" to if(wrongUtil) ColorOs17BleWrongUtilFixture::class.java else ColorOs17BleUtilFixture::class.java,
            "AdapterService" to ColorOs17BleAdapterFixture::class.java,"IScannerCallback" to ColorOs17BleCallbackFixture::class.java,
            "Util" to ColorOs17BlePermissionsFixture::class.java,
            "ScanResult" to ColorOs17BleResultFixture::class.java,"PendingIntent" to ColorOs17BleIntentFixture::class.java)
        val resolver:(String)->Class<*> = { types[it.substringAfterLast('.')] ?: Class.forName(it) }
        return try { ble17Class("ColorOs17BleContract").getConstructor(kotlin.jvm.functions.Function1::class.java).newInstance(resolver) }
        catch(e:InvocationTargetException) { throw e.targetException }
    }
    private fun method(c:Any,key:String)=ble17Call(c,"method",key) as Method
    @Test fun `new PI surface and manager private flush resolve without legacy nested types`() {
        val c=contract()
        assertEquals(PendingIntent::class.java,method(c,"controller.sendResultsByPendingIntent").parameterTypes[0])
        assertEquals(ColorOs17BleManagerFixture::class.java,method(c,"manager.handleFlushBatchResults").declaringClass)
        assertTrue(Modifier.isPrivate(method(c,"manager.handleStopScan").modifiers))
        assertEquals(listOf(Int::class.javaPrimitiveType),method(c,"controller.stopScanId").parameterTypes.toList())
        assertEquals(listOf(PendingIntent::class.java),method(c,"controller.stopScanIntent").parameterTypes.toList())
    }
    @Test fun `static permission belongs to ScanUtil and denies through its resolved method`() {
        val c=contract(); val m=method(c,"util.hasScanResultPermission")
        assertTrue(Modifier.isStatic(m.modifiers))
        assertEquals(false,m.invoke(null,ColorOs17BleAdapterFixture(),ColorOs17BleClientFixture()))
    }
    @Test fun `wrong instance permission method rejects contract instead of partially installing`() {
        try { contract(true); fail("instance permission must not be accepted") }
        catch(e:IllegalArgumentException) { assertTrue(e.message.orEmpty().contains("hasScanResultPermission")) }
    }
    @Test fun `callback registration keeps source first and bool internal last`() {
        val m=method(contract(),"map.addWithCallback")
        assertEquals(listOf(AttributionSource::class.java,WorkSource::class.java,ColorOs17BleCallbackFixture::class.java,ScanSettings::class.java,List::class.java,Boolean::class.javaPrimitiveType),m.parameterTypes.toList())
        assertEquals(ColorOs17BleAppFixture::class.java,m.returnType)
    }
    @Test fun `hot reload resolves existing service and controller before enabling hooks`() {
        val c=contract()
        val service=runCatching { ble17Call(c,"field","adapter.sAdapterService") as java.lang.reflect.Field }.getOrNull()
        val controller=runCatching { ble17Call(c,"field","adapter.mScanController") as java.lang.reflect.Field }.getOrNull()
        assertNotNull("Missing service bootstrap contract",service)
        assertNotNull("Missing controller bootstrap contract",controller)
        assertTrue(Modifier.isStatic(service!!.modifiers))
        assertEquals(ColorOs17BleControllerFixture::class.java,controller!!.type)
    }
    @Test fun `callback ownership recovery includes registrations outside active queues`() {
        val c=contract()
        val method=runCatching { method(c,"map.getAllAppsIds") }.getOrNull()
        assertNotNull("Hot reload must enumerate the whole scanner map",method)
        assertEquals(List::class.java,method!!.returnType)
    }
}
