#!/usr/bin/env python3
"""Build the host patcher jar from the stock patcher jar.

The body package carries three native libraries: the stock arm and
arm64 builds, plus our x86_64 build (prebuilt/liblspatch-x86_64.so)
so the body also runs on an x86_64 host such as redroid. Changes,
all verified by pattern before writing:
1. Drop the x86 (32-bit) native library entries.
2. In ApkPatcher.<clinit>, shrink the ARCHES array from 4 to 3,
   nop out the aastore block that added the x86 entry, and move
   the x86_64 entry from index 3 to index 2.
3. Replace assets/lspatch/metaloader.dex with our metaloader build
   (metaloader/ source): arm entries load as before, x86_64 loads
   the host library with the system class loader.
4. Replace the x86_64 native library with our build, whose entry
   lookup goes through the app class loader
   (scripts/native/patch-loader-app-loader.patch).
Usage: make-host-patcher.py <in.jar> <out.jar> <metaloader.dex> <liblspatch-x86_64.so>
"""
import struct
import sys
import zipfile

DROP = {
    "assets/lspatch/so/x86/",
    "assets/lspatch/so/x86/liblspatch.so",
}
CLASS = "org/lsposed/patch/ApkPatcher.class"
DEX = "assets/lspatch/metaloader.dex"
LIB = "assets/lspatch/so/x86_64/liblspatch.so"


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
                # iconst_4 at 4; dup/iconst_2/ldc_w/aastore at 20..25
                # (x86); dup/iconst_3/ldc_w/aastore at 26..31 (x86_64)
                assert code[4] == 0x07, f"expected iconst_4, got {code[4]:#x}"
                assert code[20] == 0x59 and code[21] == 0x05 and code[25] == 0x53, code[20:26].hex()
                assert code[26] == 0x59 and code[27] == 0x06 and code[31] == 0x53, code[26:32].hex()
                out[code_off + 4] = 0x06  # iconst_3
                for k in range(20, 26):
                    out[code_off + k] = 0x00  # nop the x86 block
                out[code_off + 27] = 0x05  # x86_64 moves to index 2
                patched = True
            p += 6 + ln
    assert patched, "clinit Code attribute not found / pattern mismatch"
    return bytes(out)


def main():
    src, dst, dex_path, lib_path = sys.argv[1:5]
    with open(dex_path, "rb") as handle:
        dex = handle.read()
    assert dex[:4] == b"dex\n", "metaloader input is not a dex file"
    with open(lib_path, "rb") as handle:
        lib = handle.read()
    assert lib[:4] == b"\x7fELF", "library input is not an ELF file"
    zin = zipfile.ZipFile(src)
    names = set(zin.namelist())
    missing = (DROP | {CLASS, DEX, LIB}) - names
    assert not missing, f"expected entries missing: {missing}"
    with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            if item.filename in DROP:
                continue
            data = zin.read(item.filename)
            if item.filename == CLASS:
                data = patch_class(data)
            elif item.filename == DEX:
                data = dex
            elif item.filename == LIB:
                data = lib
            zout.writestr(item, data)
    print(f"wrote {dst}")


if __name__ == "__main__":
    main()
