"""Find the ink bounding box of an RGBA/RGB PNG (pure Python, no PIL)."""
import struct, sys, zlib

def read_png(path):
    data = open(path, "rb").read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    pos, idat = 8, b""
    while pos < len(data):
        ln, typ = struct.unpack(">I4s", data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + ln]
        if typ == b"IHDR":
            w, h, depth, ctype = struct.unpack(">IIBB", body[:10])
        elif typ == b"IDAT":
            idat += body
        pos += 12 + ln
    assert depth == 8 and ctype in (2, 6), (depth, ctype)
    bpp = 4 if ctype == 6 else 3
    raw = zlib.decompress(idat)
    stride = w * bpp
    rows, prev, i = [], bytearray(stride), 0
    for _ in range(h):
        f = raw[i]; line = bytearray(raw[i + 1:i + 1 + stride]); i += 1 + stride
        for x in range(stride):
            a = line[x - bpp] if x >= bpp else 0
            b = prev[x]; c = prev[x - bpp] if x >= bpp else 0
            if f == 1: line[x] = (line[x] + a) & 255
            elif f == 2: line[x] = (line[x] + b) & 255
            elif f == 3: line[x] = (line[x] + ((a + b) >> 1)) & 255
            elif f == 4:
                p = a + b - c; pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[x] = (line[x] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append(line); prev = line
    return w, h, bpp, rows

def ink(px, bpp):
    if bpp == 4:
        return px[3] > 24
    return min(px[:3]) < 230

w, h, bpp, rows = read_png(sys.argv[1])
cols = [0] * w
y0, y1 = h, -1
for y, r in enumerate(rows):
    hit = False
    for x in range(w):
        if ink(r[x * bpp:(x + 1) * bpp], bpp):
            cols[x] += 1; hit = True
    if hit:
        y0 = min(y0, y); y1 = max(y1, y)
xs = [x for x in range(w) if cols[x]]
print("size", w, h, "bpp", bpp)
print("bbox x", xs[0], xs[-1], "y", y0, y1)
# column ink counts in the Z/I gap region, to find where to cut the Z for the watermark
print("min-ink columns 1300-1600:", sorted(range(1300, 1600), key=lambda x: cols[x])[:8], [cols[x] for x in sorted(range(1300, 1600), key=lambda x: cols[x])[:8]])
