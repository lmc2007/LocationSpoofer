package com.vincenthzr.locationspoofer.xposed.hooks.network

/** Prefer String PLMN constructors: legacy int constructors discard MNC leading zeroes. */
internal fun constructCompatibleCellIdentity(
    type: String, clazz: Class<*>, mcc: Int, mccStr: String, mnc: Int, mncStr: String,
    tacOrLac: Int, ciOrCid: Int, pci: Int
): Any? {
    val candidates: List<Array<out Any?>> = when (type) {
        "LTE" -> listOf(
            arrayOf(ciOrCid, pci, tacOrLac, 0, IntArray(0), 0, mccStr, mncStr, "", "", emptyList<Any>(), null),
            arrayOf(ciOrCid, pci, tacOrLac, 0, 0, mccStr, mncStr, "", ""),
            arrayOf(mcc, mnc, ciOrCid, pci, tacOrLac))
        "GSM" -> listOf(
            arrayOf(tacOrLac, ciOrCid, 0, 0, mccStr, mncStr, "", "", emptyList<Any>(), null),
            arrayOf(tacOrLac, ciOrCid, 0, 0, mccStr, mncStr, "", ""),
            arrayOf(mcc, mnc, tacOrLac, ciOrCid, 0, 0),
            arrayOf(mcc, mnc, tacOrLac, ciOrCid))
        "WCDMA", "UMTS" -> listOf(
            arrayOf(tacOrLac, ciOrCid, pci, 0, mccStr, mncStr, "", "", emptyList<Any>(), null),
            arrayOf(tacOrLac, ciOrCid, pci, 0, mccStr, mncStr, "", ""),
            arrayOf(mcc, mnc, tacOrLac, ciOrCid, pci, 0))
        "NR" -> listOf(
            arrayOf(pci, tacOrLac, 0, IntArray(0), mccStr, mncStr, ciOrCid.toLong(), "", "", emptyList<Any>()),
            arrayOf(pci, tacOrLac, 0, mccStr, mncStr, ciOrCid.toLong(), "", ""))
        else -> emptyList()
    }
    for (args in candidates) {
        for (constructor in clazz.declaredConstructors.filter { it.parameterCount == args.size }) {
            val matches = constructor.parameterTypes.zip(args).all { (parameter, value) ->
                when {
                    value == null -> !parameter.isPrimitive
                    parameter == Int::class.javaPrimitiveType -> value is Int
                    parameter == Long::class.javaPrimitiveType -> value is Long
                    else -> parameter.isInstance(value)
                }
            }
            if (matches) runCatching {
                constructor.isAccessible = true
                constructor.newInstance(*args)
            }.getOrNull()?.let { return it }
        }
    }
    return null
}
