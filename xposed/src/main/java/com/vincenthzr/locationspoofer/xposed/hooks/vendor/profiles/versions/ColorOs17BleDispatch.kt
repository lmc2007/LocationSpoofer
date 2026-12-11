package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

/** Reflective transport boundary. The caller supplies already filtered (and, if needed, truncated) data. */
internal class ColorOs17BleDispatch(private val api: ColorOs17BleContract) {
    fun send(controller: Any, app: Any, client: Any, callback: Any?, intent: Any?, values: List<Any>,
             batch: Boolean, truncated: Boolean, found: Boolean?, allowed: () -> Boolean) {
        require((callback == null) != (intent == null)) { "Ambiguous BLE transport" }
        if (values.isEmpty() || !allowed()) return
        if (found != null) {
            for (result in values) {
                if (!allowed()) return
                if (callback != null) api.invoke("callback.onFoundOrLost",callback,found,result)
                else api.invoke("controller.sendResultByPendingIntent",controller,intent,result,if(found) 2 else 4,client)
            }
        } else if (batch && !truncated) {
            // The framework owns auto-batch's onScanResult expansion, stats, and PI type 1.
            api.invoke("controller.sendBatchScanResults",controller,app,client,ArrayList(values))
        } else if (callback == null) {
            api.invoke("controller.sendResultsByPendingIntent",controller,intent,ArrayList(values),1)
        } else if (batch) {
            api.invoke("callback.onBatchScanResults",callback,ArrayList(values))
        } else {
            for (result in values) {
                if (!allowed()) return
                api.invoke("callback.onScanResult",callback,result)
            }
        }
    }
}
