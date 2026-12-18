#!/usr/bin/env python3
"""Makes a phone-mcp patch: only what changed from OLD.apk to NEW.apk (format in Patcher.java).

usage: mkpatch.py OLD.apk NEW.apk OUT.patch
rsync-style: OLD is cut into blocks, NEW is scanned with a rolling hash, matches become copy ops
(extended byte by byte both ways), the rest become add ops.
"""
import hashlib, struct, sys, zlib

B = 1024  # block size

def main(old_p, new_p, out_p):
    old = open(old_p, 'rb').read()
    new = open(new_p, 'rb').read()
    index = {}
    for i in range(0, len(old) - B + 1, B):
        blk = old[i:i + B]
        index.setdefault(zlib.adler32(blk), []).append(i)
    ops = []  # ('c', off, len) or ('a', bytes)
    lit_start = 0
    i = 0
    n = len(new)
    weak = zlib.adler32(new[0:B]) if n >= B else None
    # rolling adler32 parts
    M = 65521
    def parts(buf):
        a = 1 + sum(buf)
        b = len(buf) + sum((len(buf) - k) * buf[k] for k in range(len(buf)))
        return a % M, b % M
    a, b = parts(new[0:B]) if n >= B else (0, 0)
    while i + B <= n:
        w = (b << 16) | a
        hit = -1
        cands = index.get(w)
        if cands:
            blk = new[i:i + B]
            for c in cands:
                if old[c:c + B] == blk:
                    hit = c
                    break
        if hit >= 0:
            # extend backwards into pending literal bytes
            s, o = i, hit
            while s > lit_start and o > 0 and new[s - 1] == old[o - 1]:
                s -= 1
                o -= 1
            # extend forwards
            e, oe = i + B, hit + B
            while e < n and oe < len(old) and new[e] == old[oe]:
                e += 1
                oe += 1
            if s > lit_start:
                ops.append(('a', new[lit_start:s]))
            if ops and ops[-1][0] == 'c' and ops[-1][1] + ops[-1][2] == o:
                ops[-1] = ('c', ops[-1][1], ops[-1][2] + (e - s))
            else:
                ops.append(('c', o, e - s))
            i = lit_start = e
            if i + B <= n:
                a, b = parts(new[i:i + B])
            continue
        # roll one byte
        if i + B < n:
            out_b, in_b = new[i], new[i + B]
            a = (a - out_b + in_b) % M
            b = (b - B * out_b + a - 1) % M
        i += 1
    if lit_start < n:
        ops.append(('a', new[lit_start:]))
    body = bytearray()
    for op in ops:
        if op[0] == 'c':
            body += struct.pack('>BqI', 1, op[1], op[2])
        else:
            body += struct.pack('>BI', 2, len(op[1])) + op[1]
    body += b'\0'
    head = b'PMCPDIF1' + struct.pack('>q', len(old)) + hashlib.sha256(old).digest() \
        + struct.pack('>q', len(new)) + hashlib.sha256(new).digest()
    data = head + zlib.compress(bytes(body), 9)
    open(out_p, 'wb').write(data)
    added = sum(len(o[1]) for o in ops if o[0] == 'a')
    print(f'{out_p}: {len(data)/1024:.0f} KB (new {len(new)/1e6:.1f} MB, {len(ops)} ops, {added/1024:.0f} KB new bytes)')

if __name__ == '__main__':
    main(*sys.argv[1:4])
