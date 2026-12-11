package com.vincenthzr.locationspoofer.xposed.hooks

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/** Preserve listener exceptions for Android's Binder registration cleanup. */
internal fun invokeGnssListener(method: Method, receiver: Any, vararg arguments: Any?): Any? = try {
    method.invoke(receiver, *arguments)
} catch (error: InvocationTargetException) {
    throw error.targetException
}
