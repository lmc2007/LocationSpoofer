"""Build a standalone client probe without changing the app's Gradle project.

Outputs an APK only. Install/grant/run it explicitly; no Xposed scope is needed.
"""
import argparse
import pathlib
import subprocess
import zipfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--sdk", type=pathlib.Path, required=True)
parser.add_argument("--jdk", type=pathlib.Path, required=True)
parser.add_argument("--keystore", type=pathlib.Path, required=True)
parser.add_argument("--package", default="com.vincenthzr.locationprobe")
parser.add_argument("--output", type=pathlib.Path, required=True)
args = parser.parse_args()
root = args.output.resolve(); root.mkdir(parents=True, exist_ok=True)
classes = root / "classes"; classes.mkdir(exist_ok=True)
dex = root / "dex"; dex.mkdir(exist_ok=True)
# Removed probe sources must not remain in a later APK as stale class/dex files.
for directory, pattern in [(classes, "*.class"), (dex, "*.dex")]:
    for file in directory.rglob(pattern):
        if not file.resolve().is_relative_to(root):
            raise ValueError("Probe build output resolves outside its output directory")
        file.unlink()
sdk_jar = args.sdk / "platforms/android-37.0/android.jar"
build_tools = args.sdk / "build-tools/36.0.0"
sources = list((pathlib.Path(__file__).parent / "probe").glob("*.java"))
env = __import__("os").environ.copy(); env["JAVA_HOME"] = str(args.jdk)

def run(*command):
    subprocess.run([str(x) for x in command], check=True, env=env)

run(args.jdk / "bin/javac.exe", "-encoding", "UTF-8", "-source", "17", "-target", "17", "-classpath", sdk_jar, "-d", classes, *sources)
run(build_tools / "d8.bat", "--lib", sdk_jar, "--min-api", "26", "--output", dex, *classes.rglob("*.class"))
permissions = ["ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION", "ACCESS_WIFI_STATE", "READ_PHONE_STATE", "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "ACTIVITY_RECOGNITION", "WAKE_LOCK", "QUERY_ALL_PACKAGES"]
manifest = root / "AndroidManifest.xml"
manifest.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="''' + args.package + '''">
''' + "\n".join('<uses-permission android:name="android.permission.' + p + '"/>' for p in permissions) + '''
<application android:label="Location test probe" android:debuggable="true">
<activity android:name="com.vincenthzr.locationspoofer.probe.ProbeActivity" android:exported="true"/>
<receiver android:name="com.vincenthzr.locationspoofer.probe.ProbeReceiver" android:exported="false"/>
</application>
<instrumentation android:name="com.vincenthzr.locationspoofer.probe.ProbeInstrumentation" android:targetPackage="''' + args.package + '''"/>
</manifest>''', encoding="utf-8")
unsigned = root / "unsigned.apk"
run(build_tools / "aapt2.exe", "link", "-I", sdk_jar, "--manifest", manifest, "--min-sdk-version", "26", "--target-sdk-version", "37", "-o", unsigned)
with zipfile.ZipFile(unsigned, "a") as archive:
    for file in dex.glob("*.dex"): archive.write(file, file.name)
aligned = root / "aligned.apk"
run(build_tools / "zipalign.exe", "-f", "4", unsigned, aligned)
apk = root / "probe.apk"
run(build_tools / "apksigner.bat", "sign", "--ks", args.keystore, "--ks-key-alias", "androiddebugkey", "--ks-pass", "pass:android", "--key-pass", "pass:android", "--out", apk, aligned)
run(build_tools / "apksigner.bat", "verify", apk)
print(apk)
