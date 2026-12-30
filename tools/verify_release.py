#!/usr/bin/env python3
"""Verify existing DeepDive Gradle release outputs. No credentials or device required."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
build = root / "app/build"
outputs = build / "outputs"
sdk = Path(os.environ.get("ANDROID_HOME") or next(
    line.split("=", 1)[1] for line in (root / "local.properties").read_text().splitlines()
    if line.startswith("sdk.dir=")))
bt = sdk / "build-tools/36.0.0"
readelf = next(sdk.glob("ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-readelf"))
report = {"unit_tests": {}, "host_benchmarks": {}, "permissions": {}, "packages": {}}
blocked = set("""SYSTEM_ALERT_WINDOW BIND_ACCESSIBILITY_SERVICE BIND_NOTIFICATION_LISTENER_SERVICE
SEND_SMS READ_SMS RECEIVE_SMS CALL_PHONE READ_CONTACTS READ_MEDIA_IMAGES READ_MEDIA_VIDEO
READ_MEDIA_AUDIO READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE MANAGE_EXTERNAL_STORAGE
QUERY_ALL_PACKAGES REQUEST_INSTALL_PACKAGES""".split())

def run(*args):
    return subprocess.check_output(args, encoding="utf-8", stderr=subprocess.STDOUT)

def require(ok, error):
    if not ok:
        raise RuntimeError(error)

def single(glob):
    paths = list(build.glob(glob))
    require(len(paths) == 1, f"Expected one match for {glob}, found {paths}")
    return paths[0]

for variant in ("PlayStore", "VoiceLite", "Sideload"):
    sets = [ET.parse(f).getroot() for f in build.glob(f"test-results/test{variant}DebugUnitTest/TEST-*.xml")]
    stats = {key: sum(int(s.get(key, 0)) for s in sets) for key in ("tests", "failures", "errors", "skipped")}
    require(stats["tests"] > 0 and sum(stats[k] for k in ("failures","errors","skipped")) == 0, (variant,stats))
    report["unit_tests"][variant] = stats
    log = "\n".join(s.findtext("system-out", "") for s in sets)
    report["host_benchmarks"][variant] = {k:float(v) for k,v in re.findall(r"^([a-zA-Z_]+_(?:us|ms|mb))=([\d.]+)$",log,re.M)}
    flavor = variant[0].lower() + variant[1:]
    if variant != "Sideload":
        mf = single(f"intermediates/merged_manifests/{flavor}Release/*/AndroidManifest.xml")
        raw = mf.read_text()
        require(not any(item in raw for item in blocked), f"Unexpected capability in {flavor} manifest")
        doc = ET.fromstring(raw)
        name = "{http://schemas.android.com/apk/res/android}name"
        permissions = sorted(i.get(name) for i in doc.findall("uses-permission"))
        report["permissions"][variant] = permissions
        forbidden = {"OverlayService","SkydiveAccessibilityService","SkydiveNotificationService"}
        require(not any(i.get(name).split(".")[-1] in forbidden for i in doc.iter("service")), "Unexpected service")
        require("android.permission.RECORD_AUDIO" in permissions, "No mic permission")

lint = ET.parse(build / "reports/lint-results-playStoreRelease.xml").getroot()
issues = list(lint.iter("issue"))
counts = {key:sum(i.get("severity")==key for i in issues) for key in ("Error","Fatal","Warning","Information")}
counts["watched"] = {key:sum(i.get("id")==key for i in issues) for key in
    ("SetWorldReadable","DrawAllocation","StaticFieldLeak","DataExtractionRules","UnsafeDynamicallyLoadedCode")}
report["lint"] = counts
require(not (counts["Error"] or counts["Fatal"] or any(counts["watched"].values())), counts)
mapping = (outputs/"mapping/playStoreRelease/mapping.txt").read_text()
bridge = "ai.skydive.agent.holo.JarvisHoloOverlayManager$HoloJsBridge"
require(f"{bridge} -> {bridge}:" in mapping, "Bridge removed")
methods = ["dismissOverlay","setTouchPassThrough","triggerCloudAiHologram","saveStandaloneHtml"]
section = mapping.split(f"{bridge} -> {bridge}:",1)[1].split("\nai.",1)[0][:20000]
for method in methods:
    require(f" -> {method}\n" in section, f"Missing bridge method {method}")
report["r8"] = {"bridge_methods":methods}
for group in ("$$serializer","com.google.ai.edge.litertlm.","com.google.mlkit."):
    matches = [s for s in mapping.splitlines() if group in s and s.endswith(":") and " -> " in s and not s.startswith(" ")]
    kept = sum(s.split(" -> ")[0]==s.split(" -> ")[1][:-1] for s in matches)
    require(kept > 0, f"No preserved classes for {group}")
    report["r8"][group] = kept

certs = set()
for variant in ("playStore", "voiceLite", "sideload", "bundle"):
    bundle = variant == "bundle"
    package = single("outputs/bundle/playStoreRelease/*.aab" if bundle else f"outputs/apk/{variant}/release/*.apk")
    result = {"bytes":package.stat().st_size, "sha256":hashlib.sha256(package.read_bytes()).hexdigest()}
    if bundle:
        verification = run("jarsigner", "-verify", package)
        require("jar verified" in verification, "Invalid bundle signature")
        cert = run("keytool","-printcert","-jarfile",package)
        digest = re.search(r"SHA256: ([A-Fa-f0-9:]+)",cert).group(1).replace(":","").lower()
        result["jar_verified"] = True
    else:
        signer_args = [bt/"apksigner","verify","--verbose","--print-certs"]
        idsig = Path(str(package)+".idsig")
        if idsig.exists():
            signer_args.extend(["--v4-signature-file",idsig])
        signed = run(*signer_args,package)
        # minSdk 26 lets apksigner skip the legacy JAR check. Explicitly exercise it too.
        legacy = run(*signer_args,"--min-sdk-version","23",package)
        require("Verified using v1 scheme (JAR signing): true" in legacy, "Missing legacy signature")
        digest = re.search(r"certificate SHA-256 digest: (\w+)",signed).group(1).lower()
        result["signatures"] = {v:val for v,val in re.findall(r"Verified using (v[\d.]+) scheme[^:]*: (true|false)",signed)}
        result["signatures"]["v1"] = "true"
        require(all(result["signatures"].get(s) == "true" for s in ("v2","v3","v4")), result)
        run(bt/"zipalign","-c","-P","16","4",package)
        result["zipalign"] = True
        if variant != "sideload":
            dump = run(bt/"aapt2","dump","permissions",package)
            require(not any(x in dump for x in blocked), f"Unexpected APK permission {package}")
    certs.add(digest)
    result["signer_sha256"] = digest
    libs = {}
    with tempfile.TemporaryDirectory() as tmp, ZipFile(package) as archive:
        for entry in archive.namelist():
            if not entry.endswith(".so"): continue
            so = Path(tmp)/"lib.so"
            so.write_bytes(archive.read(entry))
            align = [int(line.split()[-1],16) for line in run(readelf,"-W","-l",so).splitlines()
                     if line.lstrip().startswith("LOAD ")]
            require(align and min(align)>=16384, f"ELF alignment {entry}: {align}")
            libs[entry] = hex(min(align))
    result["elf_min_alignment"] = libs
    runtime = any(f.endswith("/liblitertlm_jni.so") for f in libs)
    require(runtime == (bundle or variant=="playStore"), f"Bad LiteRT packaging for {variant}")
    report["packages"][variant] = result
require(len(certs)==1,"Mismatched certificates")
dest = build / "reports/DeepDive-release.json"
dest.write_text(json.dumps(report, indent=2)+"\n")
print(dest)
print(json.dumps(report,indent=2))
