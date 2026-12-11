package com.vincenthzr.locationspoofer.xposed.hooks

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GnssListenerInvocationTest {
    class Listener(val failure: IOException) {
        fun deliver(value: String): String = value
        fun fail(): Unit = throw failure
    }
    @Test fun `callback return values and exception identity survive reflection`() {
        val failure = IOException("dead listener")
        val listener = Listener(failure)
        assertEquals("data", invokeGnssListener(Listener::class.java.getMethod("deliver", String::class.java), listener, "data"))
        val caught = assertThrows(IOException::class.java) {
            invokeGnssListener(Listener::class.java.getMethod("fail"), listener)
        }
        assertSame(failure, caught)
    }
}
