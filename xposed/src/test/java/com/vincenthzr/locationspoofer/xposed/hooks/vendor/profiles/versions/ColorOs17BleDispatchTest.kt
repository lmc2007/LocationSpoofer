package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import org.junit.Assert.*
import org.junit.Test

class ColorOs17BleDispatchTest {
    private class Callback : ColorOs17BleCallbackFixture {
        val events=mutableListOf<Pair<String,Any>>()
        var after:()->Unit={}
        override fun onScanResult(result:ColorOs17BleResultFixture) { events+="single" to result; after() }
        override fun onBatchScanResults(results:List<ColorOs17BleResultFixture>) { events+="batch" to results; after() }
        override fun onFoundOrLost(found:Boolean,result:ColorOs17BleResultFixture) { events+="found:$found" to result; after() }
    }
    private class Harness {
        val controller=ColorOs17BleControllerFixture(); val app=ColorOs17BleAppFixture(); val client=ColorOs17BleClientFixture()
        private val contract=ColorOs17BleContractTest().contract()
        private val dispatcher=ble17Class("ColorOs17BleDispatch").getConstructor(contract.javaClass).newInstance(contract)
        fun send(cb:Any?,pi:Any?,values:List<ColorOs17BleResultFixture>,batch:Boolean=false,truncated:Boolean=false,found:Boolean?=null,allowed:()->Boolean={true}) {
            ble17Call(dispatcher,"send",controller,app,client,cb,pi,values,batch,truncated,found,allowed)
        }
    }
    @Test fun `regular callback and PI each receive one selected transport with exact event kind`() {
        val h=Harness(); val r=ColorOs17BleResultFixture("AA"); val cb=Callback(); val pi=ColorOs17BleIntentFixture()
        h.send(cb,null,listOf(r)); assertEquals(listOf("single" to r),cb.events); assertTrue(h.controller.deliveries.isEmpty())
        h.send(null,pi,listOf(r)); assertEquals(listOf(Triple("pi:1",listOf(r),pi)),h.controller.deliveries)
    }
    @Test fun `full batch delegates once to framework for auto batch routing and does not double send`() {
        val h=Harness(); val cb=Callback(); val r=ColorOs17BleResultFixture("AA")
        h.send(cb,null,listOf(r),batch=true)
        assertEquals(listOf(Triple("batch",listOf(r),h.client)),h.controller.deliveries)
        assertTrue(cb.events.isEmpty())
    }
    @Test fun `truncated callback uses batch sink while PI preserves list type one`() {
        val h=Harness(); val cb=Callback(); val r=ColorOs17BleResultFixture("AA"); val pi=ColorOs17BleIntentFixture()
        h.send(cb,null,listOf(r),batch=true,truncated=true)
        assertEquals(listOf("batch" to listOf(r)),cb.events)
        h.send(null,pi,listOf(r),batch=true,truncated=true)
        assertEquals(listOf(Triple("pi:1",listOf(r),pi)),h.controller.deliveries)
    }
    @Test fun `found and lost keep boolean or PI bit and owning client`() {
        val h=Harness(); val cb=Callback(); val r=ColorOs17BleResultFixture("AA"); val pi=ColorOs17BleIntentFixture()
        h.send(cb,null,listOf(r),found=true); h.send(cb,null,listOf(r),found=false)
        assertEquals(listOf("found:true" to r,"found:false" to r),cb.events)
        h.send(null,pi,listOf(r),found=true); h.send(null,pi,listOf(r),found=false)
        assertEquals(listOf(Triple("pi-one:2",r,h.client),Triple("pi-one:4",r,h.client)),h.controller.deliveries)
    }
    @Test fun `permission denial and stop inside callback prevent remaining deliveries`() {
        val h=Harness(); val cb=Callback(); val a=ColorOs17BleResultFixture("AA"); val b=ColorOs17BleResultFixture("BB")
        h.send(cb,null,listOf(a),allowed={false}); assertTrue(cb.events.isEmpty())
        var active=true; cb.after={active=false}
        h.send(cb,null,listOf(a,b),allowed={active})
        assertEquals(listOf("single" to a),cb.events)
    }
    @Test fun `ambiguous callback plus PI fails without delivering and empty flush is silent`() {
        val h=Harness(); val cb=Callback(); val pi=ColorOs17BleIntentFixture(); val r=ColorOs17BleResultFixture("AA")
        try { h.send(cb,pi,listOf(r)); fail("ambiguous transport") } catch(_:IllegalArgumentException) {}
        h.send(cb,null,emptyList(),batch=true)
        assertTrue(h.controller.deliveries.isEmpty()); assertTrue(cb.events.isEmpty())
    }
}
