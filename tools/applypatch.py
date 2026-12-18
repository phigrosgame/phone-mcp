#!/usr/bin/env python3
"""Checks a patch the way the phone does: applypatch.py OLD.apk PATCH OUT.apk"""
import hashlib, io, struct, sys, zlib
old = open(sys.argv[1], 'rb').read(); p = open(sys.argv[2], 'rb').read()
assert p[:8] == b'PMCPDIF1'
ol, = struct.unpack('>q', p[8:16]); osha = p[16:48]; nl, = struct.unpack('>q', p[48:56]); nsha = p[56:88]
assert ol == len(old) and hashlib.sha256(old).digest() == osha, 'old mismatch'
body = io.BytesIO(zlib.decompress(p[88:])); out = bytearray()
while True:
    op = body.read(1)[0]
    if op == 0: break
    if op == 1:
        off, ln = struct.unpack('>qI', body.read(12)); out += old[off:off + ln]
    else:
        ln, = struct.unpack('>I', body.read(4)); out += body.read(ln)
assert len(out) == nl and hashlib.sha256(out).digest() == nsha, 'new mismatch'
open(sys.argv[3], 'wb').write(out); print('ok', len(out))
