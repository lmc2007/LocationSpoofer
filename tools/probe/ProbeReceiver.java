package com.vincenthzr.locationspoofer.probe;

import android.content.*;
import android.location.*;
import android.bluetooth.le.*;
import java.util.*;

public class ProbeReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if ("probe.location".equals(intent.getAction())) {
            ProbeInstrumentation.location("location-pending", intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location.class));
        } else if ("probe.ble".equals(intent.getAction())) {
            int error = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0);
            if (error != 0) {
                org.json.JSONObject e = ProbeInstrumentation.event("ble-error");
                ProbeInstrumentation.put(e, "code", error); ProbeInstrumentation.EVENTS.add(e);
            }
            ArrayList<ScanResult> values = intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult.class);
            if (values != null) for (ScanResult value : values) ProbeInstrumentation.scan("ble-pending", intent.getIntExtra(BluetoothLeScanner.EXTRA_CALLBACK_TYPE, 1), value);
        }
    }
}
