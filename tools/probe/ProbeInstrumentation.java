package com.vincenthzr.locationspoofer.probe;

import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.hardware.*;
import android.location.*;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiInfo;
import android.os.*;
import android.telephony.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** Independent consumer: it has no Xposed code and uses only Android client APIs. */
public class ProbeInstrumentation extends Instrumentation {
    static final List<JSONObject> EVENTS = Collections.synchronizedList(new ArrayList<>());
    private Bundle arguments;
    private HandlerThread callbackThread;
    private Handler handler;

    @Override public void onCreate(Bundle args) { super.onCreate(args); arguments = args == null ? new Bundle() : args; start(); }
    static JSONObject event(String kind) {
        JSONObject value = new JSONObject();
        put(value, "kind", kind); put(value, "receivedNs", SystemClock.elapsedRealtimeNanos());
        return value;
    }
    static void put(JSONObject object, String key, Object value) {
        try { object.put(key, value); } catch (JSONException error) { throw new IllegalStateException(error); }
    }
    static void location(String kind, Location location) {
        JSONObject value = event(kind);
        if (location != null) {
            put(value, "provider", location.getProvider()); put(value, "latitude", location.getLatitude());
            put(value, "longitude", location.getLongitude()); put(value, "altitude", location.getAltitude());
            put(value, "hasAltitude", location.hasAltitude()); put(value, "accuracy", location.getAccuracy());
            put(value, "hasVerticalAccuracy", location.hasVerticalAccuracy());
            if (location.hasVerticalAccuracy()) put(value, "verticalAccuracy", location.getVerticalAccuracyMeters());
            put(value, "speed", location.getSpeed()); put(value, "bearing", location.getBearing());
            put(value, "timestampNs", location.getElapsedRealtimeNanos()); put(value, "mock", location.isMock());
            Bundle extras = location.getExtras();
            if (extras != null) for (String key : new String[]{"satellites", "satellites_in_view", "satellites_used_in_fix"}) {
                if (extras.containsKey(key)) put(value, key, extras.getInt(key));
            }
            if (Build.VERSION.SDK_INT >= 34) {
                put(value, "hasMslAltitude", location.hasMslAltitude());
                if (location.hasMslAltitude()) put(value, "mslAltitude", location.getMslAltitudeMeters());
                put(value, "hasMslAccuracy", location.hasMslAltitudeAccuracy());
            }
        } else put(value, "null", true);
        EVENTS.add(value);
    }
    static void scan(String kind, int type, ScanResult result) {
        JSONObject value = event(kind); put(value, "callbackType", type);
        put(value, "address", result.getDevice().getAddress()); put(value, "rssi", result.getRssi());
        put(value, "timestampNs", result.getTimestampNanos());
        byte[] bytes = result.getScanRecord() == null ? new byte[0] : result.getScanRecord().getBytes();
        put(value, "recordBytes", bytes.length); EVENTS.add(value);
    }
    private int integer(String key, int fallback) { return Integer.parseInt(arguments.getString(key, Integer.toString(fallback))); }
    private void observe() { SystemClock.sleep(integer("seconds", 12) * 1000L); }

    @Override public void onStart() {
        JSONObject report = new JSONObject(); Bundle output = new Bundle(); EVENTS.clear();
        put(report, "captureStartedNs", SystemClock.elapsedRealtimeNanos());
        Activity foreground = integer("foreground", 1) == 1 ? startActivitySync(
            new Intent(getTargetContext(), ProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) : null;
        PowerManager.WakeLock wake = getTargetContext().getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocationProbe:Capture");
        if (integer("holdWake", 1) == 1) wake.acquire((integer("seconds", 12) + 30L) * 1000L);
        callbackThread = new HandlerThread("LocationSpoofer-Probe"); callbackThread.start();
        handler = new Handler(callbackThread.getLooper());
        try {
            put(report, "package", getTargetContext().getPackageName()); put(report, "uid", android.os.Process.myUid());
            put(report, "captureId", arguments.getString("captureId", "manual"));
            String mode = arguments.getString("mode", "location"); put(report, "mode", mode);
            switch (mode) {
                case "location": probeLocation(); break;
                case "sensors": probeSensors(); break;
                case "ble": probeBle(); break;
                case "wifi": probeWifi(); break;
                case "cell": probeCell(); break;
                case "inventory": probeInventory(); break;
                case "combined": probeCombined(); break;
                case "gnss": probeGnss(); break;
                case "geocode": probeGeocode(); break;
                default: throw new IllegalArgumentException("Unknown mode " + mode);
            }
            put(report, "result", "CAPTURED");
        } catch (Throwable error) {
            put(report, "result", "ERROR"); put(report, "error", android.util.Log.getStackTraceString(error));
        } finally {
            put(report, "captureFinishedNs", SystemClock.elapsedRealtimeNanos());
            callbackThread.quitSafely();
            if (wake.isHeld()) wake.release();
            if (foreground != null) runOnMainSync(foreground::finish);
            synchronized (EVENTS) { put(report, "events", new JSONArray(EVENTS)); }
            try (java.io.FileOutputStream stream = getTargetContext().openFileOutput("probe-report.json", Context.MODE_PRIVATE)) {
                stream.write(report.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception error) { put(report, "writeError", error.toString()); put(report, "result", "ERROR"); }
            // Sensor captures exceed Binder's transaction limit. Transfer the report through run-as.
            output.putString("result", report.optString("result"));
            output.putString("captureId", report.optString("captureId"));
            output.putString("reportFile", "files/probe-report.json");
            // Capture success is deliberately not a claim that spoofing passed.
            finish("ERROR".equals(report.optString("result")) ? 0 : -1, output);
        }
    }
    private void probeCombined() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(5);
        try {
            List<Callable<Void>> tasks = Arrays.asList(
                () -> { probeSensors(); return null; },
                () -> { probeLocation(); return null; },
                () -> { probeBle(); return null; },
                () -> { probeCell(); return null; },
                () -> { probeGnss(); return null; });
            for (Future<Void> result : workers.invokeAll(tasks)) result.get();
        } finally { workers.shutdownNow(); }
    }
    private int eventCount(String... kinds) {
        Set<String> included = new HashSet<>(Arrays.asList(kinds));
        synchronized (EVENTS) {
            int count = 0;
            for (JSONObject value : EVENTS) if (included.contains(value.optString("kind"))) count++;
            return count;
        }
    }
    private void observeStop(String source, String... kinds) {
        int count = eventCount(kinds); SystemClock.sleep(2000);
        JSONObject stopped = event("after-stop"); put(stopped, "source", source);
        put(stopped, "additionalEvents", eventCount(kinds) - count); EVENTS.add(stopped);
    }
    private void probeGeocode() {
        Geocoder geocoder = new Geocoder(getTargetContext(), Locale.US);
        for (String operation : new String[]{"reverse", "forward"}) {
            Geocoder.GeocodeListener listener = new Geocoder.GeocodeListener() {
                @Override public void onGeocode(List<Address> addresses) {
                    JSONObject value = event("geocode-" + operation); JSONArray rows = new JSONArray();
                    for (Address address : addresses) {
                        JSONObject row = new JSONObject();
                        if (address.hasLatitude()) put(row, "latitude", address.getLatitude());
                        if (address.hasLongitude()) put(row, "longitude", address.getLongitude());
                        rows.put(row);
                    }
                    put(value, "addresses", rows); EVENTS.add(value);
                }
                @Override public void onError(String error) {
                    JSONObject value = event("geocode-error"); put(value, "operation", operation);
                    put(value, "error", error); EVENTS.add(value);
                }
            };
            if ("reverse".equals(operation)) geocoder.getFromLocation(1, 2, 1, listener);
            else geocoder.getFromLocationName("ColorOS17 Probe", 1, listener);
        }
        observe();
    }
    private void probeGnss() {
        LocationManager manager = getTargetContext().getSystemService(LocationManager.class);
        GnssStatus.Callback callback = new GnssStatus.Callback() {
            @Override public void onStarted() { EVENTS.add(event("gnss-started")); }
            @Override public void onStopped() { EVENTS.add(event("gnss-stopped")); }
            @Override public void onFirstFix(int milliseconds) {
                JSONObject value = event("gnss-first-fix"); put(value, "ttffMs", milliseconds); EVENTS.add(value);
            }
            @Override public void onSatelliteStatusChanged(GnssStatus status) {
                JSONObject value = event("gnss-status"); JSONArray satellites = new JSONArray();
                for (int i = 0; i < status.getSatelliteCount(); i++) {
                    JSONObject satellite = new JSONObject();
                    put(satellite, "svid", status.getSvid(i)); put(satellite, "constellation", status.getConstellationType(i));
                    put(satellite, "cn0", status.getCn0DbHz(i)); put(satellite, "elevation", status.getElevationDegrees(i));
                    put(satellite, "azimuth", status.getAzimuthDegrees(i)); put(satellite, "used", status.usedInFix(i));
                    put(satellite, "ephemeris", status.hasEphemerisData(i)); put(satellite, "almanac", status.hasAlmanacData(i));
                    put(satellite, "hasCarrier", status.hasCarrierFrequencyHz(i));
                    if (status.hasCarrierFrequencyHz(i)) put(satellite, "carrierHz", status.getCarrierFrequencyHz(i));
                    satellites.put(satellite);
                }
                put(value, "satellites", satellites); EVENTS.add(value);
            }
        };
        OnNmeaMessageListener nmea = (sentence, timestamp) -> {
            JSONObject value = event("nmea"); put(value, "sentence", sentence); put(value, "timestampMs", timestamp); EVENTS.add(value);
        };
        LocationListener locationListener = value -> location("gnss-location", value);
        try {
            try {
                boolean accepted = manager.registerGnssStatusCallback(command -> handler.post(command), callback);
                JSONObject value = event("gnss-registration"); put(value, "accepted", accepted); EVENTS.add(value);
            } catch (SecurityException denied) {
                JSONObject value = event("gnss-denied"); put(value, "error", denied.toString()); EVENTS.add(value);
            }
            try {
                boolean accepted = manager.addNmeaListener(command -> handler.post(command), nmea);
                JSONObject value = event("nmea-registration"); put(value, "accepted", accepted); EVENTS.add(value);
            } catch (SecurityException denied) {
                JSONObject value = event("nmea-denied"); put(value, "error", denied.toString()); EVENTS.add(value);
            }
            try { manager.requestLocationUpdates("gps", 1000L, 0f, locationListener, callbackThread.getLooper()); }
            catch (SecurityException denied) {
                JSONObject value = event("gnss-location-denied"); put(value, "error", denied.toString()); EVENTS.add(value);
            }
            observe();
        } finally {
            manager.unregisterGnssStatusCallback(callback); manager.removeNmeaListener(nmea);
            manager.removeUpdates(locationListener);
        }
        observeStop("gnss", "gnss-started", "gnss-stopped", "gnss-first-fix", "gnss-status", "nmea", "gnss-location");
    }
    private void probeInventory() throws Exception {
        getUiAutomation().adoptShellPermissionIdentity();
        try {
            Context context = getTargetContext();
            UserManager manager = context.getSystemService(UserManager.class);
            List<?> users = (List<?>) UserManager.class.getMethod("getUserHandles", boolean.class).invoke(manager, true);
            java.lang.reflect.Method create = Context.class.getMethod("createContextAsUser", UserHandle.class, int.class);
            for (Object user : users) {
                Context userContext = (Context) create.invoke(context, user, 0);
                List<android.content.pm.ApplicationInfo> apps = userContext.getPackageManager().getInstalledApplications(0);
                JSONObject value = event("inventory"); put(value, "user", user.toString());
                put(value, "installedCount", apps.size()); JSONObject probes = new JSONObject();
                for (android.content.pm.ApplicationInfo app : apps) {
                    if (app.packageName.startsWith("com.vincenthzr.locationprobe")) put(probes, app.packageName, app.uid);
                }
                put(value, "probes", probes); EVENTS.add(value);
            }
        } finally { getUiAutomation().dropShellPermissionIdentity(); }
    }
    private void probeLocation() {
        LocationManager manager = getTargetContext().getSystemService(LocationManager.class);
        String provider = arguments.getString("provider", "gps");
        for (String name : manager.getAllProviders()) {
            try { location("last:" + name, manager.getLastKnownLocation(name)); }
            catch (RuntimeException error) { JSONObject e = event("last-error"); put(e, "error", error.toString()); EVENTS.add(e); }
        }
        CancellationSignal cancellation = new CancellationSignal();
        LocationListener listener = value -> location("continuous", value);
        PendingIntent pending = PendingIntent.getBroadcast(getTargetContext(), 1,
            new Intent(getTargetContext(), ProbeReceiver.class).setAction("probe.location"),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        boolean usePending = integer("pending", 0) == 1;
        try {
            LocationRequest.Builder builder = new LocationRequest.Builder(500)
                .setDurationMillis(integer("durationMs", 10000));
            LocationRequest request = builder.build();
            if (integer("cancel", 0) == 2) { cancellation.cancel(); EVENTS.add(event("cancel-before-request")); }
            EVENTS.add(event("current-request"));
            try {
                manager.getCurrentLocation(provider, request, cancellation, command -> handler.post(command), value -> location("current", value));
            } catch (OperationCanceledException canceled) {
                EVENTS.add(event("current-canceled"));
            } catch (SecurityException denied) {
                JSONObject value = event("location-denied"); put(value, "operation", "current");
                put(value, "error", denied.toString()); EVENTS.add(value);
            }
            if (integer("cancel", 0) == 1) { cancellation.cancel(); EVENTS.add(event("cancel-request")); }
            if (integer("currentOnly", 0) == 0) {
                try {
                    if (usePending) manager.requestLocationUpdates(provider, 500L, 0f, pending);
                    else manager.requestLocationUpdates(provider, 500L, 0f, listener, callbackThread.getLooper());
                } catch (SecurityException denied) {
                    JSONObject value = event("location-denied"); put(value, "operation", "continuous");
                    put(value, "error", denied.toString()); EVENTS.add(value);
                }
            }
            observe();
        } finally {
            cancellation.cancel(); manager.removeUpdates(listener); manager.removeUpdates(pending); pending.cancel();
        }
        observeStop("location", "current", "continuous", "location-pending");
    }
    private void probeSensors() {
        SensorManager manager = getTargetContext().getSystemService(SensorManager.class);
        SensorEventListener listener = new SensorEventListener() {
            public void onAccuracyChanged(Sensor sensor, int accuracy) {}
            public void onSensorChanged(SensorEvent sample) {
                if (EVENTS.size() >= integer("maxEvents", 300000)) return;
                JSONObject value = event("sensor"); put(value, "type", sample.sensor.getType());
                put(value, "timestampNs", sample.timestamp); put(value, "accuracy", sample.accuracy);
                JSONArray values = new JSONArray(); for (float f : sample.values) values.put(Float.isFinite(f) ? (Object) Float.valueOf(f) : JSONObject.NULL);
                put(value, "values", values); EVENTS.add(value);
            }
        };
        try {
            for (int type : new int[]{Sensor.TYPE_STEP_COUNTER, Sensor.TYPE_STEP_DETECTOR, Sensor.TYPE_ACCELEROMETER,
                    Sensor.TYPE_GYROSCOPE, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY, Sensor.TYPE_ROTATION_VECTOR,
                    Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR, Sensor.TYPE_ORIENTATION}) {
                Sensor sensor = manager.getDefaultSensor(type, false);
                JSONObject value = event("subscription"); put(value, "type", type);
                put(value, "accepted", sensor != null && manager.registerListener(listener, sensor, 50000, handler)); EVENTS.add(value);
            }
            observe();
        } finally { manager.unregisterListener(listener); }
        observeStop("sensors", "sensor");
    }
    private void probeBle() {
        BluetoothAdapter adapter = getTargetContext().getSystemService(BluetoothManager.class).getAdapter();
        BluetoothLeScanner scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (scanner == null) throw new IllegalStateException("Bluetooth scanner unavailable");
        ScanCallback callback = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) { scan("ble", type, result); }
            @Override public void onBatchScanResults(List<ScanResult> results) { for (ScanResult r : results) scan("ble-batch", 1, r); }
            @Override public void onScanFailed(int code) { JSONObject e = event("ble-error"); put(e, "code", code); EVENTS.add(e); }
        };
        ArrayList<ScanFilter> filters = new ArrayList<>();
        String address = arguments.getString("address");
        if (address != null) filters.add(new ScanFilter.Builder().setDeviceAddress(address).build());
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(integer("callbackType", 1)).setReportDelay(integer("delayMs", 0))
            .setMatchMode(integer("matchMode", ScanSettings.MATCH_MODE_AGGRESSIVE)).build();
        PendingIntent pending = PendingIntent.getBroadcast(getTargetContext(), 2,
            new Intent(getTargetContext(), ProbeReceiver.class).setAction("probe.ble"),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        boolean usePending = integer("pending", 0) == 1;
        boolean started = false;
        try {
            if (usePending) {
                int status = scanner.startScan(filters, settings, pending);
                JSONObject e = event("ble-start"); put(e, "status", status); EVENTS.add(e);
            } else scanner.startScan(filters, settings, callback);
            started = true;
            int flushAt = integer("flushAt", -1);
            for (int second = 0; second < integer("seconds", 12); second++) {
                SystemClock.sleep(1000);
                if (second + 1 == flushAt && !usePending) { EVENTS.add(event("flush-request")); scanner.flushPendingScanResults(callback); }
            }
        } catch (SecurityException denied) {
            JSONObject value = event("ble-denied"); put(value, "error", denied.toString()); EVENTS.add(value);
        } finally {
            if (started) {
                if (usePending) scanner.stopScan(pending); else scanner.stopScan(callback);
            }
            pending.cancel();
        }
        observeStop("ble", "ble", "ble-batch", "ble-pending");
    }
    private void probeWifi() {
        WifiManager manager = getTargetContext().getSystemService(WifiManager.class);
        WifiInfo info = manager.getConnectionInfo(); JSONObject connected = event("wifi-connected");
        put(connected, "ssid", info.getSSID()); put(connected, "bssid", info.getBSSID()); put(connected, "rssi", info.getRssi()); EVENTS.add(connected);
        for (android.net.wifi.ScanResult result : manager.getScanResults()) {
            JSONObject value = event("wifi-scan"); put(value, "ssid", result.SSID); put(value, "bssid", result.BSSID);
            put(value, "rssi", result.level); EVENTS.add(value);
        }
    }
    private void cells(String kind, List<CellInfo> cells) {
        JSONObject value = event(kind); JSONArray values = new JSONArray();
        if (cells != null) for (CellInfo cell : cells) {
            JSONObject item = new JSONObject(); put(item, "type", cell.getClass().getSimpleName());
            put(item, "registered", cell.isRegistered()); put(item, "description", cell.toString());
            if (cell instanceof CellInfoLte) {
                CellIdentityLte identity = ((CellInfoLte)cell).getCellIdentity();
                put(item, "ci", identity.getCi()); put(item, "tac", identity.getTac()); put(item, "pci", identity.getPci());
                put(item, "mcc", identity.getMccString()); put(item, "mnc", identity.getMncString());
            }
            values.put(item);
        }
        put(value, "cells", values); EVENTS.add(value);
    }
    private final class CellListener extends TelephonyCallback implements TelephonyCallback.CellInfoListener {
        @Override public void onCellInfoChanged(List<CellInfo> values) { cells("cell-listener", values); }
    }
    private void probeCell() {
        TelephonyManager manager = getTargetContext().getSystemService(TelephonyManager.class);
        cells("cell-cached", manager.getAllCellInfo());
        CellListener listener = new CellListener();
        manager.registerTelephonyCallback(command -> handler.post(command), listener);
        try {
          manager.requestCellInfoUpdate(command -> handler.post(command), new TelephonyManager.CellInfoCallback() {
            @Override public void onCellInfo(List<CellInfo> values) { cells("cell-current", values); }
            @Override public void onError(int code, Throwable detail) { JSONObject e = event("cell-error"); put(e,"code",code); EVENTS.add(e); }
          });
          observe();
        } finally { manager.unregisterTelephonyCallback(listener); }
        observeStop("cell", "cell-current", "cell-listener");
    }
}
