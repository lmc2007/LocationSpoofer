package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch

/** Reflection keeps the initial RED a missing-component assertion, not a compilation error. */
internal fun ble17Class(name: String): Class<*> {
    val type = runCatching { Class.forName("com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions.$name") }.getOrNull()
    assertNotNull("Missing ColorOS17 implementation: $name", type)
    return type!!
}

internal fun ble17Call(target: Any, name: String, vararg args: Any?): Any? {
    val method = target.javaClass.methods.singleOrNull { it.name == name && it.parameterCount == args.size }
    assertNotNull("Missing ColorOS17 behavior: $name/${args.size}",method)
    return try { method!!.invoke(target, *args) } catch (e: InvocationTargetException) { throw e.targetException }
}

class ColorOs17BleStateTest {
    @Test fun `framework migration flush retains samples but explicit stop has no tail`() {
        for (migration in listOf(true, false)) {
            val state = ColorOs17BleState<String>(10, 30000)
            val owner = Any(); val app = Any(); val client = Any()
            val token = state.bind(owner, app, client, 7, "session")
            state.buffer(token, "AA", "sample", 0)
            val flushed = state.platformStop(owner, app, migration) {
                val current = state.bind(owner, app, client, 7, "session")
                state.drain(current, 100)
            }
            assertEquals(if (migration) listOf("sample") else emptyList<String>(), flushed)
            assertFalse(state.has(token))
        }
    }
    @Test fun `advertiser edits retain lost history without repeating first match`() {
        val state = ColorOs17BleState<String>(10, 30000)
        val owner = Any(); val app = Any(); val client = Any()
        val config = org.json.JSONObject("""{"start_timestamp":123,"bluetooth_json":[{"address":"AA"},{"address":"BB"}]}""")
        val first = state.bind(owner, app, client, 7, ColorOs17BlePolicy.revision(config, "settings"))
        assertEquals(listOf("a", "b"), state.track(first, linkedMapOf("AA" to "a", "BB" to "b"), 0, 1, 500, 1000).found)
        config.put("bluetooth_json", org.json.JSONArray("""[{"address":"BB","rssi":-30}]"""))
        val edited = state.bind(owner, app, client, 7, ColorOs17BlePolicy.revision(config, "settings"))
        val changes = state.track(edited, mapOf("BB" to "b-new"), 1100, 1, 500, 1000)
        assertEquals(listOf("a"), changes.lost)
        assertTrue(changes.found.isEmpty())
    }
    private class EqualClient(val id: Int) {
        override fun equals(other: Any?) = other is EqualClient && other.id == id
        override fun hashCode() = id
    }
    private fun state(capacity: Int = 3) = ble17Class("ColorOs17BleState").getConstructor(Int::class.javaPrimitiveType, Long::class.javaPrimitiveType).newInstance(capacity, 30_000L)
    private fun bind(s: Any, owner: Any, app: Any, client: Any, id: Int = 7, revision: String = "a") = ble17Call(s, "bind", owner, app, client, id, revision) as Long
    private fun buffer(s: Any, token: Long, address: String, value: String, now: Long = 0) { ble17Call(s, "buffer", token, address, value, now) }
    private fun drain(s: Any, token: Long, now: Long = 0) = ble17Call(s, "drain", token, now) as List<*>
    private fun track(s: Any, token: Long, values: Map<String, String>, now: Long, sightings: Int = 1, window: Long = 500, lost: Long = 1000): Pair<List<*>, List<*>> {
        val delta = ble17Call(s, "track", token, values, now, sightings, window, lost)!!
        return (ble17Call(delta, "getFound") as List<*>) to (ble17Call(delta, "getLost") as List<*>)
    }
    @Test fun `same identity retains buffer but equal scanner id replacement cannot inherit it`() {
        val s = state(); val owner = Any(); val app = Any(); val client = EqualClient(7)
        val first = bind(s, owner, app, client); buffer(s, first, "AA", "old")
        assertEquals(first, bind(s, owner, app, client))
        val replacement = bind(s, owner, Any(), EqualClient(7))
        assertNotEquals(first, replacement)
        assertEquals(emptyList<String>(), drain(s, first))
        assertEquals(emptyList<String>(), drain(s, replacement))
    }
    @Test fun `different owners may use the same scanner id without stealing data`() {
        val s = state(); val a = bind(s, Any(), Any(), EqualClient(7)); val b = bind(s, Any(), Any(), EqualClient(7))
        buffer(s,a,"AA","a"); buffer(s,b,"AA","b")
        assertEquals(listOf("a"),drain(s,a)); assertEquals(listOf("b"),drain(s,b))
    }
    @Test fun `client clone replacement invalidates token even with same app and id`() {
        val s=state(); val owner=Any(); val app=Any()
        val a=bind(s,owner,app,EqualClient(7)); buffer(s,a,"AA","old")
        val b=bind(s,owner,app,EqualClient(7))
        assertNotEquals(a,b); assertFalse(ble17Call(s,"has",a) as Boolean)
    }
    @Test fun `batch is buffered bounded and only delivered by drain once`() {
        val s=state(2); val t=bind(s,Any(),Any(),Any())
        buffer(s,t,"AA","a",0); buffer(s,t,"BB","b",1); buffer(s,t,"CC","c",2)
        assertEquals(listOf("b","c"),drain(s,t,2))
        assertTrue(drain(s,t,2).isEmpty())
        buffer(s,t,"DD","stale",3)
        assertTrue(drain(s,t,30_004).isEmpty())
    }
    @Test fun `new observation replaces same address but preserves its sample value`() {
        val s=state(); val t=bind(s,Any(),Any(),Any())
        buffer(s,t,"AA","old",0); buffer(s,t,"AA","latest",10)
        assertEquals(listOf("latest"),drain(s,t,20))
    }
    @Test fun `config revision revokes queued batch and first match state`() {
        val s=state(); val o=Any(); val a=Any(); val c=Any(); val t=bind(s,o,a,c)
        buffer(s,t,"AA","old"); assertEquals(listOf("old"),track(s,t,mapOf("AA" to "old"),0).first)
        val next=bind(s,o,a,c,revision="b")
        assertNotEquals(t,next); assertTrue(drain(s,t).isEmpty())
        assertEquals(listOf("new"),track(s,next,mapOf("AA" to "new"),0).first)
    }
    @Test fun `sticky first match needs four sightings within window and lost uses last allowed value`() {
        val s=state(); val t=bind(s,Any(),Any(),Any())
        for(now in listOf(0L,250L,500L)) assertTrue(track(s,t,mapOf("AA" to "a"),now,4,1500,3000).first.isEmpty())
        assertEquals(listOf("last"),track(s,t,mapOf("AA" to "last"),750,4,1500,3000).first)
        assertTrue(track(s,t,emptyMap(),3749,4,1500,3000).second.isEmpty())
        assertEquals(listOf("last"),track(s,t,emptyMap(),3750,4,1500,3000).second)
        assertTrue(track(s,t,emptyMap(),4000,4,1500,3000).second.isEmpty())
    }
    @Test fun `sticky sightings separated by missing observations do not accumulate`() {
        val s=state(); val t=bind(s,Any(),Any(),Any())
        track(s,t,mapOf("AA" to "a"),0,4,1500,3000)
        track(s,t,emptyMap(),250,4,1500,3000)
        for(now in listOf(500L,750L,1000L)) assertTrue(track(s,t,mapOf("AA" to "a"),now,4,1500,3000).first.isEmpty())
        assertEquals(listOf("a"),track(s,t,mapOf("AA" to "a"),1250,4,1500,3000).first)
    }
    @Test fun `permission revocation discards batch and lost information without reviving token`() {
        val s=state(); val t=bind(s,Any(),Any(),Any())
        buffer(s,t,"AA","secret"); track(s,t,mapOf("AA" to "secret"),0)
        ble17Call(s,"clearPayload",t)
        assertTrue(drain(s,t).isEmpty()); assertTrue(track(s,t,emptyMap(),2000).second.isEmpty())
        assertTrue(ble17Call(s,"has",t) as Boolean)
    }
    @Test fun `queue reconcile compares object identity and removes suspended or stopped clients`() {
        val s=state(); val o=Any(); val c=EqualClient(7); val t=bind(s,o,Any(),c)
        ble17Call(s,"retain",o,listOf(EqualClient(7)))
        assertFalse(ble17Call(s,"has",t) as Boolean)
    }
    @Test fun `unregister owner cleanup and close invalidate all pending tokens`() {
        val s=state(); val o=Any(); val a=Any(); val t=bind(s,o,a,Any())
        ble17Call(s,"remove",o,a); assertFalse(ble17Call(s,"has",t) as Boolean)
        val u=bind(s,o,Any(),Any()); ble17Call(s,"removeOwner",o); assertFalse(ble17Call(s,"has",u) as Boolean)
        val v=bind(s,Any(),Any(),Any()); ble17Call(s,"close"); assertFalse(ble17Call(s,"has",v) as Boolean)
        assertEquals(0L,bind(s,Any(),Any(),Any()))
    }
    @Test fun `concurrent close cannot retain a late queued sample`() {
        val s=state(); val t=bind(s,Any(),Any(),Any()); val gate=CountDownLatch(1)
        val worker=Thread { gate.await(); repeat(1000) { buffer(s,t,"AA","late",0) } }
        worker.start(); gate.countDown(); ble17Call(s,"close"); worker.join()
        assertTrue(drain(s,t).isEmpty())
    }
    @Test fun `regular ticks are gated independently of batch drains`() {
        val s=state(); val t=bind(s,Any(),Any(),Any())
        assertTrue(ble17Call(s,"regularDue",t,0L) as Boolean)
        assertFalse(ble17Call(s,"regularDue",t,250L) as Boolean)
        assertTrue(ble17Call(s,"regularDue",t,1000L) as Boolean)
    }
    @Test fun `stop blocks rediscovery during nested platform flush until an accepted start`() {
        val s=state(); val o=Any(); val app=Any(); val c=Any(); val t=bind(s,o,app,c)
        buffer(s,t,"AA","old")
        ble17Call(s,"stop",o,app)
        assertEquals(0L,bind(s,o,app,c))
        assertTrue(drain(s,t).isEmpty())
        ble17Call(s,"start",o,app)
        val next=bind(s,o,app,c)
        assertNotEquals(0L,next); assertNotEquals(t,next); assertTrue(drain(s,next).isEmpty())
    }
    @Test fun `full and truncated flush recipients are selected by framework report slots`() {
        val s=ble17Class("ColorOs17BlePolicy").getField("INSTANCE").get(null)
        assertTrue(ble17Call(s,"flushRecipient",true,0,7,42,9) as Boolean)
        assertFalse(ble17Call(s,"flushRecipient",true,0,7,-1,9) as Boolean)
        assertTrue(ble17Call(s,"flushRecipient",true,1,9,42,9) as Boolean)
        assertFalse(ble17Call(s,"flushRecipient",true,1,8,42,9) as Boolean)
        assertFalse(ble17Call(s,"flushRecipient",false,0,7,42,9) as Boolean)
    }
}
