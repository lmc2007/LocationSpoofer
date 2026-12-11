package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import org.junit.Assert.*
import org.junit.Test

class ColorOs17BleScopeTest {
    private fun scope()=ble17Class("ColorOs17BleScope").getConstructor().newInstance()
    @Test fun `synthetic auto batch callbacks are denied after token invalidation even if registration disappeared`() {
        val s=scope(); val owner=Any(); val callback=Any(); var active=true
        val block:()->Unit={
            assertEquals(true,ble17Call(s,"callback",callback))
            active=false
            assertEquals(false,ble17Call(s,"callback",callback))
        }
        ble17Call(s,"run",owner,callback,null,{active},block)
        assertNull(ble17Call(s,"callback",callback))
    }
    @Test fun `PI gate binds both controller and intent and does not claim unrelated callback`() {
        val s=scope(); val owner=Any(); val pi=Any()
        ble17Call(s,"run",owner,null,pi,{true},{
            assertEquals(true,ble17Call(s,"intent",owner,pi))
            assertNull(ble17Call(s,"intent",Any(),pi))
            assertNull(ble17Call(s,"callback",Any()))
        })
    }
    @Test fun `permission exception fails closed and nested throwing scope restores previous session`() {
        val s=scope(); val owner=Any(); val cb=Any(); val other=Any()
        ble17Call(s,"run",owner,cb,null,{true},{
            try {
                ble17Call(s,"run",owner,other,null,{throw SecurityException("revoked")},{
                    assertEquals(false,ble17Call(s,"callback",other))
                    throw IllegalStateException("transport")
                })
            } catch(_:IllegalStateException) {}
            assertEquals(true,ble17Call(s,"callback",cb))
            assertNull(ble17Call(s,"callback",other))
        })
        assertNull(ble17Call(s,"callback",cb))
    }
    @Test fun `synthetic context cannot authorize a real delivery on another thread`() {
        val s=scope(); val cb=Any(); var observed:Any?="not-run"
        ble17Call(s,"run",Any(),cb,null,{true},{
            val thread=Thread { observed=ble17Call(s,"callback",cb) }; thread.start(); thread.join()
        })
        assertNull(observed)
    }
}
