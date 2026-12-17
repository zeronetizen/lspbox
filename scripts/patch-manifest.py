#!/usr/bin/env python3
"""Flip android:exported to true for named activities in a binary AndroidManifest.xml inside an APK."""
import struct, sys, zipfile, shutil, os

apk_in, apk_out = sys.argv[1], sys.argv[2]
targets = set(sys.argv[3:])

with zipfile.ZipFile(apk_in) as z:
    data = bytearray(z.read('AndroidManifest.xml'))
    infos = z.infolist()
    contents = {i.filename: z.read(i.filename) for i in infos}

# parse string pool
def u16(o): return struct.unpack_from('<H', data, o)[0]
def u32(o): return struct.unpack_from('<I', data, o)[0]

strings = []
off = 8
while off < len(data):
    ctype, hsize, csize = u16(off), u16(off+2), u32(off+4)
    if ctype == 0x0001:  # string pool
        count, flags, strings_start = u32(off+8), u32(off+16), u32(off+20)
        utf8 = flags & 0x100
        for i in range(count):
            so = off + strings_start + u32(off + hsize + i*4)
            if utf8:
                # skip utf16 length, then utf8 length
                p = so
                for _ in range(2):
                    b = data[p]; p += 1
                    if b & 0x80: p += 1
                end = data.index(0, p)
                strings.append(data[p:end].decode('utf-8', 'replace'))
            else:
                ln = u16(so)
                strings.append(data[so+2:so+2+ln*2].decode('utf-16-le', 'replace'))
    elif ctype == 0x0102:  # start element
        name_idx = u32(off+20)
        attr_start, attr_size, attr_count = u16(off+24), u16(off+26), u16(off+28)
        elem = strings[name_idx] if name_idx < len(strings) else ''
        if elem == 'activity':
            attrs = {}
            for i in range(attr_count):
                ao = off + 16 + attr_start + i*attr_size
                aname = u32(ao+4)
                aval = u32(ao+8)
                atype = data[ao+15]
                adata = u32(ao+16)
                attrs[strings[aname] if aname < len(strings) else str(aname)] = (ao, aval, atype, adata)
            name_val = attrs.get('name')
            act_name = strings[name_val[1]] if name_val and name_val[1] < len(strings) else ''
            if act_name in targets and 'exported' in attrs:
                ao = attrs['exported'][0]
                struct.pack_into('<I', data, ao+16, 0xFFFFFFFF)
                print('exported=true:', act_name)
    if csize == 0: break
    off += csize

contents['AndroidManifest.xml'] = bytes(data)
with zipfile.ZipFile(apk_out, 'w', zipfile.ZIP_DEFLATED) as z:
    for i in infos:
        if i.filename.startswith('META-INF/'):
            continue
        z.writestr(i.filename, contents[i.filename])
print('written', apk_out)
