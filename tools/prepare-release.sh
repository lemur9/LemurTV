#!/usr/bin/env bash
# Prepare local artifacts only. Publishing remains an explicit step.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 tools/privacy-check.py
tasks=(:app:assembleRelease)
if [[ ${1:-} == --include-debug ]]; then
    tasks+=(:app:assembleDebug)
    shift
fi
./gradlew "${tasks[@]}" "$@"
python3 - "${#tasks[@]}" <<'PY'
import hashlib, json, pathlib, re, shutil, subprocess, os, sys
root = pathlib.Path("app/build/outputs/apk")
sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
if not sdk:
    sdk = next(line.split("=",1)[1] for line in pathlib.Path("local.properties").read_text().splitlines() if line.startswith("sdk.dir="))
signer = pathlib.Path(sdk)/"build-tools"/"37.0.0"/"apksigner"
lines = []
for variant in ["release", "debug"][:int(sys.argv[1])]:
    folder = root/variant
    meta = json.loads((folder/"output-metadata.json").read_text())
    item, = meta["elements"]
    suffix = "-debug" if variant == "debug" else ""
    if meta["applicationId"] != "io.github.lemur9.lemurtv" + (".debug" if suffix else ""):
        sys.exit("Unexpected package")
    if not lines:
        version, code = item["versionName"], item["versionCode"]
        if not re.fullmatch(r"[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}", version):
            sys.exit("Expected major.minor.patch")
        output = pathlib.Path("build/releases") / ("v" + version + ("-both" if sys.argv[1]=="2" else ""))
        output.mkdir(parents=True, exist_ok=True)
    if (version, code) != (item["versionName"], item["versionCode"]):
        sys.exit("Mismatched versions")
    source = folder/item["outputFile"]
    subprocess.run(["python3","tools/privacy-check.py","--apk",str(source)],check=True)
    subprocess.run([signer,"verify","--print-certs",source],check=True)
    name = f"LemurTV-v{version}-arm{suffix}.apk"
    target = output/name
    shutil.copyfile(source, target)
    lines.append(hashlib.sha256(target.read_bytes()).hexdigest()+"  "+name+"\n")
(output/"SHA256SUMS.txt").write_text("".join(lines))
print(output)
PY
