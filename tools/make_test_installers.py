#!/usr/bin/env python3
"""Small NSIS installers in all the ways they are packed, for tools/test_mod_import.sh (no game files, no program)."""
import lzma, os, random, struct, sys, zlib

VAR = {'INSTDIR': 21, 'OUTDIR': 22, 'PLUGINSDIR': 26, '_OUTDIR': 31, 'BF2': 33}


def stored(data):
    """Deflate with stored blocks as NSIS writes them (no complement of the length), then a packed end."""
    out, cut = b'', len(data) * 3 // 4
    for i in range(0, cut, 65535):
        part = data[i:min(i + 65535, cut)]
        out += b'\0' + struct.pack('<H', len(part)) + part
    end = data[cut:]
    if end.isascii(): return out + deflate(end)
    return out + b'\1' + struct.pack('<H', len(end)) + end


def deflate(data):
    c = zlib.compressobj(9, zlib.DEFLATED, -15)
    return c.compress(data) + c.flush()


def lzma_raw(data):
    c = lzma.compress(data, lzma.FORMAT_ALONE, preset=6)       # 5 bytes of properties, 8 of size, the data
    return c[:5] + c[13:]


class Strings:
    def __init__(self, kind):
        self.kind, self.data = kind, b'\0\0' if kind != 'old' else b'\0'

    def add(self, s):
        if not s: return 0
        at = len(self.data) // (1 if self.kind == 'old' else 2)
        for i, part in enumerate(s.split('$')):
            if i:
                name = next(v for v in sorted(VAR, key=len, reverse=True) if part.startswith(v))
                n, part = VAR[name], part[len(name):]
                self.data += {'old': bytes([253, n | 128, 128]), 'new': struct.pack('<HBB', 3, n | 128, 128),
                              'park': struct.pack('<HH', 0xE001, n | 0x8000)}[self.kind]
            if self.kind == 'old': self.data += b''.join(bytes([252, c]) if c >= 252 else bytes([c]) for c in part.encode('latin-1'))
            else: self.data += part.encode('utf-16-le')
        self.data += b'\0' if self.kind == 'old' else b'\0\0'
        return at


def installer(steps, pack='deflate', solid=False, kind='old'):
    """steps: ('dir', path), ('var', name, text), ('file', name, data)"""
    s, entries, data, known = Strings(kind), [], b'', {}
    packer = {'deflate': deflate, 'stored': stored, 'lzma': lzma_raw, 'raw': None}[pack]
    for step in steps:
        if step[0] == 'dir': entries.append((11, s.add(step[1]), 1, 0, 0, 0, 0))
        elif step[0] == 'var': entries.append((25, VAR[step[1]], s.add(step[2]), 0, 0, 0, 0))
        else:
            if step[2] not in known:
                known[step[2]] = len(data)
                block = step[2]
                if packer and not solid and len(block) > 8: block = packer(block); data += struct.pack('<I', len(block) | 1 << 31) + block
                else: data += struct.pack('<I', len(block)) + block
            entries.append((20, 1, s.add(step[1]), known[step[2]], 0, 0, 0))
    e = b''.join(struct.pack('<7i', *x) for x in entries)
    at = 300
    blocks = [(at, 0), (at, 0), (at, len(entries)), (at + len(e), 0), (at + len(e) + len(s.data), 0), (0, 0), (0, 0), (0, 0)]
    header = (struct.pack('<I', 0x81) + b''.join(struct.pack('<II', *b) for b in blocks)).ljust(300, b'\0') + e + s.data
    if solid: body = packer(struct.pack('<I', len(header)) + header + data)
    else:
        packed = packer(header) if packer else header
        body = struct.pack('<I', len(packed) | (1 << 31 if packer else 0)) + packed + data
    # the program at the front holds a zip marker, like a mod's own archives inside
    front = (b'MZ' + b'PK\3\4\x14\0\0\0\x08\0' + bytes(16) + b'\x05\0\0\0a.txt').ljust(3 * 512, b'\x90')
    whole = front + struct.pack('<I', 0) + b'\xef\xbe\xad\xdeNullsoftInst' + struct.pack('<II', len(header), 28 + len(body) + 4) + body
    return whole + struct.pack('<I', zlib.crc32(whole[512:]))


def main(out):
    r = random.Random(1)
    # half of all byte values: zlib then packs it, and writes no stored block of its own (with the complement)
    noise, text = bytes(r.randrange(128, 256) for _ in range(200000)), b''.join(b'ObjectTemplate.create %d\n' % (i * i) for i in range(20000))
    mod = [('file', '$PLUGINSDIR\\page.bmp', b'picture'), ('dir', '$INSTDIR\\mods\\Test2'), ('file', 'Mod.desc', b'<mod>Test</mod>'),
           ('file', 'ClientArchives.con', b'fileManager.mountArchive Objects.zip Objects\n'), ('file', 'Objects.zip', noise), ('file', 'setup.exe', b'MZ program'),
           ('var', '_OUTDIR', '$OUTDIR'), ('dir', '$_OUTDIR\\AI'), ('file', 'AIDefault.ai', text), ('dir', '$_OUTDIR\\AI\\Deep'), ('file', 'empty.con', b''),
           ('file', 'copy.ai', text), ('dir', '$INSTDIR\\MODS\\test2\\ai'), ('file', 'Same folder.ai', b'one folder on Windows'),
           ('dir', '$INSTDIR\\mods\\Tool'), ('file', 'mod.desc', b'a web server'), ('file', 'index.php', b'<?php ?>')]
    maps = [('dir', '$BF2\\mods\\TEST2\\levels\\Map_One'), ('file', 'server.zip', noise[:5000]), ('dir', '$BF2\\mods\\TEST2\\levels\\Map_Two'),
            ('file', 'server.zip', text), ('dir', '$BF2\\mods\\TEST2'), ('file', 'mod.png', b'new picture')]
    evil = [('dir', '$INSTDIR\\mods\\..\\..\\..\\up'), ('file', 'x.con', b'out'), ('dir', '$INSTDIR\\mods\\Evil'), ('file', 'mod.desc', b'e'),
            ('file', 'clientarchives.con', b'c'), ('file', '..\\..\\..\\y.con', b'out')]
    # what zlib cannot pack it stores with the complement, as some installers of NSIS 3 have it
    full = bytes(r.randrange(256) for _ in range(len(noise)))
    standard = [(*s[:2], full) if s[1] == 'Objects.zip' else s for s in mod]
    files = {'standard': installer(standard, kind='new'), 'solid-standard': installer(standard, solid=True, kind='new'), 'stored': installer(mod, 'stored'), 'deflate': installer(mod), 'raw': installer(mod, 'raw'), 'lzma': installer(mod, 'lzma'),
             'solid-deflate': installer(mod, solid=True), 'solid-stored': installer(mod, 'stored', True), 'solid-lzma': installer(mod, 'lzma', True),
             'unicode': installer(mod, 'lzma', True, 'new'), 'unicode2': installer(mod, 'deflate', False, 'park'),
             'maps': installer(maps), 'maps-solid': installer(maps, 'lzma', True), 'evil': installer(evil)}
    whole = files['stored']
    files['cut'], files['cut-solid'] = whole[:len(whole) * 2 // 3], files['solid-lzma'][:-90000]
    files['damaged'] = whole[:150000] + bytes([whole[150000] ^ 1]) + whole[150001:]
    files['damaged-solid'] = files['solid-lzma'][:150000] + b'damaged!' + files['solid-lzma'][150008:]
    files['bzip2'] = whole[:1536 + 28] + b'\0\2\0\x80' + b'1\5' + whole[1536 + 34:]
    files['garbage'] = whole[:1536 + 28] + bytes(r.randrange(256) for _ in range(3000)) + whole[1536 + 3028:]
    for name in 'bzip2', 'garbage':                               # whole files, but not of a known kind
        data = files[name][:-4]
        files[name] = data + struct.pack('<I', zlib.crc32(data[512:]))
    for name, data in files.items():
        with open(os.path.join(out, name + '.exe'), 'wb') as f: f.write(data)
    with open(os.path.join(out, 'noise'), 'wb') as f: f.write(noise)
    with open(os.path.join(out, 'full'), 'wb') as f: f.write(full)
    with open(os.path.join(out, 'text'), 'wb') as f: f.write(text)


main(sys.argv[1])
