package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

/** Owns sampled data, never Android registrations. All keys use object identity, not ScanClient.equals. */
internal class ColorOs17BleState<T>(private val capacity: Int, private val maxAgeMillis: Long) : AutoCloseable {
    data class Changes<T>(val found: List<T>, val lost: List<T>)
    private data class Sample<T>(val value: T, val at: Long)
    private class Seen<T>(var value: T, var last: Long, val first: Long, var sightings: Int = 1, var reported: Boolean = false)
    private class Session<T>(val owner: Any, val app: Any, val client: Any, val id: Int, val revision: String) {
        val batch = linkedMapOf<String, Sample<T>>()
        val seen = linkedMapOf<String, Seen<T>>()
        var regularAt: Long? = null
    }
    private val sessions = linkedMapOf<Long, Session<T>>()
    private val stopped = java.util.IdentityHashMap<Any, MutableSet<Any>>()
    private var serial = 0L
    private var closed = false

    @Synchronized fun bind(owner: Any, app: Any, client: Any, id: Int, revision: String): Long {
        if (closed || stopped[owner]?.contains(app) == true) return 0
        val previous = sessions.entries.firstOrNull { it.value.owner === owner && (it.value.app === app || it.value.id == id) }
        if (previous != null) {
            val s = previous.value
            if (s.app === app && s.client === client && s.revision == revision) return previous.key
            sessions.remove(previous.key)
        }
        return (++serial).also { sessions[it] = Session(owner, app, client, id, revision) }
    }
    @Synchronized fun has(token: Long): Boolean = !closed && sessions.containsKey(token)
    @Synchronized fun retain(owner: Any, clients: Collection<Any>) {
        sessions.entries.removeAll { it.value.owner === owner && clients.none { c -> c === it.value.client } }
    }
    @Synchronized fun remove(owner: Any, app: Any) { sessions.entries.removeAll { it.value.owner === owner && it.value.app === app } }
    @Synchronized fun stop(owner: Any, app: Any) {
        stopped.getOrPut(owner) { java.util.Collections.newSetFromMap(java.util.IdentityHashMap()) }.add(app)
        remove(owner,app)
    }
    fun <R> platformStop(owner: Any, app: Any, migrating: Boolean, operation: () -> R): R {
        if (!migrating) stop(owner, app)
        return try { operation() } finally {
            // A migration's original call owns its final authorized flush.
            if (migrating) remove(owner, app)
        }
    }
    /** Called only after the platform has accepted a new start, or forgotten an unregistered app. */
    @Synchronized fun start(owner: Any, app: Any) {
        stopped[owner]?.let { it.remove(app); if(it.isEmpty()) stopped.remove(owner) }
    }
    @Synchronized fun removeOwner(owner: Any) { sessions.entries.removeAll { it.value.owner === owner }; stopped.remove(owner) }
    @Synchronized fun clearPayload(token: Long) {
        sessions[token]?.let { it.batch.clear(); it.seen.clear(); it.regularAt = null }
    }
    @Synchronized fun buffer(token: Long, address: String, value: T, now: Long) {
        val s = sessions[token] ?: return
        s.batch.entries.removeAll { now - it.value.at > maxAgeMillis }
        s.batch.remove(address)
        s.batch[address] = Sample(value, now)
        while (s.batch.size > capacity.coerceAtLeast(1)) s.batch.remove(s.batch.keys.first())
    }
    /** Drain consumes the sampled values; a second system flush without observations is empty. */
    @Synchronized fun drain(token: Long, now: Long): List<T> {
        val s = sessions[token] ?: return emptyList()
        val result = s.batch.values.filter { now - it.at in 0..maxAgeMillis }.map { it.value }
        s.batch.clear()
        return result
    }
    @Synchronized fun regularDue(token: Long, now: Long): Boolean {
        val s = sessions[token] ?: return false
        if (s.regularAt?.let { now - it < 1000 } == true) return false
        s.regularAt = now
        return true
    }
    @Synchronized fun track(token: Long, values: Map<String, T>, now: Long, sightings: Int, foundWindow: Long, lostAfter: Long): Changes<T> {
        val s = sessions[token] ?: return Changes(emptyList(), emptyList())
        val found = mutableListOf<T>(); val lost = mutableListOf<T>()
        s.seen.entries.removeAll { (address, entry) ->
            if (address in values) false
            else if (!entry.reported) true
            else if (now - entry.last >= lostAfter) { lost += entry.value; true } else false
        }
        for ((address, value) in values) {
            var entry = s.seen[address]
            if (entry == null || (!entry.reported && now - entry.first > foundWindow)) {
                entry = Seen(value, now, now)
                s.seen[address] = entry
            } else { entry.value = value; entry.last = now; entry.sightings++ }
            if (!entry.reported && entry.sightings >= sightings.coerceAtLeast(1)) {
                entry.reported = true; found += value
            }
        }
        return Changes(found, lost)
    }
    @Synchronized override fun close() { closed = true; sessions.clear(); stopped.clear() }
}
