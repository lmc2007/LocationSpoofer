package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import com.vincenthzr.locationspoofer.xposed.utils.CallScope

/** A stopped session must not turn the remainder of a synthetic auto-batch into unclassified real data. */
internal class ColorOs17BleScope {
    private class Entry(val owner: Any, val callback: Any?, val intent: Any?, val allowed: () -> Boolean)
    private val scope = CallScope<Entry>()
    fun run(owner: Any, callback: Any?, intent: Any?, allowed: () -> Boolean, send: () -> Unit) {
        scope.withValue(Entry(owner,callback,intent,allowed),send)
    }
    fun callback(receiver: Any): Boolean? {
        val entry=scope.current ?: return null
        return if(entry.callback===receiver) allowed(entry) else null
    }
    fun intent(owner: Any, intent: Any): Boolean? {
        val entry=scope.current ?: return null
        return if(entry.owner===owner && entry.intent==intent) allowed(entry) else null
    }
    private fun allowed(entry: Entry): Boolean = try { entry.allowed() } catch(_:Throwable) { false }
}
