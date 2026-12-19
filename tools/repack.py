"""Keeps the patch small when this machine's zlib deflates differently from the one that built OLD:
rebuilds NEW by copying OLD and replacing only the entries whose content (CRC) changed.
usage: python3 -I tools/repack.py OLD.apk NEW_UNSIGNED.apk OUT_UNSIGNED.apk"""
import sys, zipfile, shutil, subprocess, tempfile, os
old, new, out = sys.argv[1:4]
zo, zn = zipfile.ZipFile(old), zipfile.ZipFile(new)
co = {i.filename: i for i in zo.infolist()}
cn = {i.filename: i for i in zn.infolist()}
changed = [n for n in cn if n not in co or co[n].CRC != cn[n].CRC or co[n].compress_type != cn[n].compress_type]
gone = [n for n in co if n not in cn or n in changed]
shutil.copyfile(old, out)
if gone:
    subprocess.check_call(["zip", "-q", "-d", out] + gone)
tmp = tempfile.mkdtemp()
for n in changed:
    zn.extract(n, tmp)
stored = [n for n in changed if cn[n].compress_type == zipfile.ZIP_STORED]
defl = [n for n in changed if n not in stored]
if defl:
    subprocess.check_call(["zip", "-q", "-X", "-9", os.path.abspath(out)] + defl, cwd=tmp)
if stored:
    subprocess.check_call(["zip", "-q", "-X", "-0", os.path.abspath(out)] + stored, cwd=tmp)
print("replaced:", changed, "removed:", [n for n in gone if n not in changed])
