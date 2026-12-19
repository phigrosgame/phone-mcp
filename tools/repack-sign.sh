#!/usr/bin/env bash
# Run after build.sh when the patch from tools/release.sh comes out huge (tens of MB):
# this machine's zlib deflates the big assets differently from the one that built OLD.
# Rebuilds phone-mcp.apk from releases/phone-mcp-OLD.apk, replacing only entries whose content changed,
# then aligns and signs it with release-key/ (new key + lineage). Then run tools/release.sh OLD again.
# usage: bash tools/repack-sign.sh OLD   (e.g. 6.22)
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
BT="$(ls -d /usr/lib/android-sdk/build-tools/* | head -n1)"
RK="$HERE/release-key"
python3 -I "$HERE/tools/repack.py" "$HERE/releases/phone-mcp-$1.apk" "$HERE/build/unaligned.apk" /tmp/repack.apk
"$BT/zipalign" -f -p 4 /tmp/repack.apk /tmp/repack-al.apk
"$BT/apksigner" sign --v1-signing-enabled false --v2-signing-enabled false --v4-signing-enabled false \
  --key "$RK/key.pk8" --cert "$RK/cert.pem" --lineage "$RK/lineage" --out "$HERE/phone-mcp.apk" /tmp/repack-al.apk
"$BT/apksigner" verify "$HERE/phone-mcp.apk" && echo "repacked: phone-mcp.apk"
