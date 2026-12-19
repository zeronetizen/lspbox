#!/usr/bin/env python3
"""Build an arm-only patcher jar from the stock patcher jar.

Two changes, both verified by pattern before writing:
1. Drop the x86 / x86_64 native library entries.
2. In ApkPatcher.<clinit>, shrink the ARCHES array from 4 to 2 and
   nop out the two aastore blocks that added the x86 entries, so the
   packer only adds the arm libraries instead of failing on the
   missing x86 ones.
Usage: make-patcher.py <in.jar> <out.jar>
"""
import struct, sys, zipfile

DROP = {
    "assets/lspatch/so/x86/",
    "assets/lspatch/so/x86/liblspatch.so",
    "assets/lspatch/so/x86_64/",
    "assets/lspatch/so/x86_64/liblspatch.so",
}
CLASS = "org/lsposed/patch/ApkPatcher.class"


def patch_class(data: bytes) -> bytes:
    assert data[:4] == b"\xca\xfe\xba\xbe", "not a class file"
    cp_count = struct.unpack_from(">H", data, 8)[0]
    utf8 = {}
    p = 10
    i = 1
    while i < cp_count:
        tag = data[p]
        if tag == 1:  # Utf8
            ln = struct.unpack_from(">H", data, p + 1)[0]
            utf8[i] = data[p + 3:p + 3 + ln].decode("utf-8", "replace")
            p += 3 + ln
        elif tag in (7, 8, 16, 19, 20):
            p += 3
        elif tag in (15,):
            p += 4
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            p += 5
        elif tag in (5, 6):
            p += 9
            i += 1
        else:
            raise ValueError(f"unknown cp tag {tag} at {p}")
        i += 1
    p += 6  # access, this, super
    interfaces = struct.unpack_from(">H", data, p)[0]
    p += 2 + 2 * interfaces

    def skip_members(p):
        count = struct.unpack_from(">H", data, p)[0]
        p += 2
        for _ in range(count):
            p += 6
            attrs = struct.unpack_from(">H", data, p)[0]
            p += 2
            for _ in range(attrs):
                ln = struct.unpack_from(">I", data, p + 2)[0]
                p += 6 + ln
        return p

    p = skip_members(p)  # fields
    methods = struct.unpack_from(">H", data, p)[0]
    p += 2
    out = bytearray(data)
    patched = False
    for _ in range(methods):
        name_idx = struct.unpack_from(">H", data, p + 2)[0]
        name = utf8.get(name_idx, "")
        attrs = struct.unpack_from(">H", data, p + 6)[0]
        p += 8
        for _ in range(attrs):
            attr_name = utf8.get(struct.unpack_from(">H", data, p)[0], "")
            ln = struct.unpack_from(">I", data, p + 2)[0]
            if name == "<clinit>" and attr_name == "Code":
                code_len = struct.unpack_from(">I", data, p + 6 + 4)[0]
                code_off = p + 6 + 8
                code = data[code_off:code_off + code_len]
                # iconst_4 at 4; dup/iconst_2/ldc_w/aastore at 20..25;
                # dup/iconst_3/ldc_w/aastore at 26..31
                assert code[4] == 0x07, f"expected iconst_4, got {code[4]:#x}"
                assert code[20] == 0x59 and code[21] == 0x05 and code[25] == 0x53, code[20:26].hex()
                assert code[26] == 0x59 and code[27] == 0x06 and code[31] == 0x53, code[26:32].hex()
                out[code_off + 4] = 0x05  # iconst_2
                for k in range(20, 32):
                    out[code_off + k] = 0x00  # nop
                patched = True
            p += 6 + ln
    assert patched, "clinit Code attribute not found / pattern mismatch"
    return bytes(out)


def main():
    src, dst = sys.argv[1], sys.argv[2]
    zin = zipfile.ZipFile(src)
    names = set(zin.namelist())
    missing = DROP - names
    assert not missing, f"expected entries missing: {missing}"
    with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            if item.filename in DROP:
                continue
            data = zin.read(item.filename)
            if item.filename == CLASS:
                data = patch_class(data)
            zout.writestr(item, data)
    print(f"wrote {dst}")


if __name__ == "__main__":
    main()
