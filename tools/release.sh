#!/usr/bin/env bash
# After build.sh: keeps this build as a release and makes a patch from the version on the phone.
# usage: tools/release.sh OLD_VERSION   (e.g. 6.3; must be the APK actually installed on the phone:
#        compare `sha256sum releases/phone-mcp-OLD.apk` with the phone's base.apk first)
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
NEW="$(grep -o 'versionName = "[^"]*"' "$HERE/app/build.gradle.kts" | sed 's/.*"\(.*\)"/\1/')"
cp "$HERE/phone-mcp.apk" "$HERE/releases/phone-mcp-$NEW.apk"
python3 -I "$HERE/tools/mkpatch.py" "$HERE/releases/phone-mcp-$1.apk" "$HERE/releases/phone-mcp-$NEW.apk" "$HERE/releases/phone-mcp-$1-to-$NEW.patch"
python3 -I "$HERE/tools/applypatch.py" "$HERE/releases/phone-mcp-$1.apk" "$HERE/releases/phone-mcp-$1-to-$NEW.patch" /tmp/check.apk
cmp /tmp/check.apk "$HERE/releases/phone-mcp-$NEW.apk" && echo "patch ok: releases/phone-mcp-$1-to-$NEW.patch"
