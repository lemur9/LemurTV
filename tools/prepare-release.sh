#!/usr/bin/env bash
# Prepare local artifacts only. Publishing remains an explicit step.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 tools/privacy-check.py
./gradlew :app:assembleRelease "$@"
python3 - <<'PY'
import hashlib, json, pathlib, re, shutil, subprocess, os, sys
root = pathlib.Path("app/build/outputs/apk")
sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
if not sdk:
    sdk = next(line.split("=",1)[1] for line in pathlib.Path("local.properties").read_text().splitlines() if line.startswith("sdk.dir="))
signer = pathlib.Path(sdk)/"build-tools"/"37.0.0"/"apksigner"
folder = root/"release"
meta = json.loads((folder/"output-metadata.json").read_text())
item, = meta["elements"]
if meta["applicationId"] != "io.github.lemur9.lemurtv":
    sys.exit("Unexpected package")
version = item["versionName"]
if not re.fullmatch(r"[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}", version):
    sys.exit("Expected major.minor.patch")
output = pathlib.Path("build/releases") / ("v" + version)
output.mkdir(parents=True, exist_ok=True)
source = folder/item["outputFile"]
subprocess.run(["python3","tools/privacy-check.py","--apk",str(source)],check=True)
subprocess.run([signer,"verify","--print-certs",source],check=True)
target = output/f"LemurTV-v{version}-arm.apk"
shutil.copyfile(source, target)
digest = hashlib.sha256(target.read_bytes()).hexdigest()
(output/"SHA256SUMS.txt").write_text(f"{digest}  {target.name}\n")
print(output)
PY
