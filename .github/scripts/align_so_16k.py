#!/usr/bin/env python3
"""Align all uncompressed (STORED) .so entries in an APK to 16KB boundaries.

Android's dlopen() requires page-aligned data offsets for native libraries loaded
directly out of APKs (including assets/lspatch/so/<abi>/liblspatch.so).
Existing JAR signature entries (META-INF/*.SF, *.RSA, *.DSA, *.EC, MANIFEST.MF)
are stripped so the caller can re-sign cleanly with apksigner.
"""

import struct
import sys
import zipfile

ALIGN = 16384
ALIGN_TAG = 0xD935  # Android zipalign extra field ID

SIG_ENTRIES_PREFIX = "META-INF/"
SIG_EXTS = (".SF", ".RSA", ".DSA", ".EC")


def is_signature_entry(name: str) -> bool:
    if not name.startswith(SIG_ENTRIES_PREFIX):
        return False
    upper = name.upper()
    return upper == "META-INF/MANIFEST.MF" or upper.endswith(SIG_EXTS)


def pad_extra(existing: bytes, data_offset: int, align: int) -> bytes:
    rem = data_offset % align
    if rem == 0:
        return existing
    pad = align - rem
    return existing + (b"\x00" * pad)


def align_apk(src_path: str, dst_path: str) -> None:
    with open(src_path, "rb") as fin, zipfile.ZipFile(src_path, "r") as zin:
        entries = [i for i in zin.infolist() if not is_signature_entry(i.filename)]
        cd_records = []
        with open(dst_path, "wb") as fout:
            for info in entries:
                # Read raw local header to locate raw compressed payload without recompressing.
                fin.seek(info.header_offset)
                lhdr = fin.read(30)
                if len(lhdr) != 30 or struct.unpack_from("<I", lhdr, 0)[0] != 0x04034B50:
                    raise ValueError(f"Invalid local header for {info.filename}")
                _, ver_needed, flag_bits, comp, mod_time, mod_date, crc, csize, usize, fnlen, exlen = (
                    struct.unpack("<IHHHHHIIIHH", lhdr)
                )
                # Use Central Directory sizes/crc in case source used data descriptor (bit 3).
                flag_bits &= ~0x0008
                crc = info.CRC
                csize = info.compress_size
                usize = info.file_size
                fin.seek(info.header_offset + 30 + fnlen + exlen)
                payload = fin.read(csize)
                if len(payload) != csize:
                    raise ValueError(f"Short read for {info.filename}")

                fname_bytes = info.filename.encode("utf-8")
                extra = b""
                local_offset = fout.tell()
                if comp == 0:
                    base_data_offset = local_offset + 30 + len(fname_bytes)
                    align = ALIGN if info.filename.endswith(".so") else 4
                    extra = pad_extra(extra, base_data_offset, align)
                # Strip data-descriptor and keep UTF-8 flag if filename has non-ASCII bytes.
                if info.flag_bits & 0x0800:
                    flag_bits |= 0x0800

                fout.write(
                    struct.pack(
                        "<IHHHHHIIIHH",
                        0x04034B50,
                        info.extract_version,
                        flag_bits,
                        comp,
                        mod_time,
                        mod_date,
                        crc,
                        csize,
                        usize,
                        len(fname_bytes),
                        len(extra),
                    )
                )
                fout.write(fname_bytes)
                fout.write(extra)
                fout.write(payload)

                comment = info.comment or b""
                cd_records.append(
                    struct.pack(
                        "<IHHHHHHIIIHHHHHII",
                        0x02014B50,
                        info.create_version,
                        info.extract_version,
                        flag_bits,
                        comp,
                        mod_time,
                        mod_date,
                        crc,
                        csize,
                        usize,
                        len(fname_bytes),
                        0,  # central dir extra
                        len(comment),
                        0,  # disk number start
                        info.internal_attr,
                        info.external_attr,
                        local_offset,
                    )
                    + fname_bytes
                    + comment
                )

            cd_offset = fout.tell()
            for rec in cd_records:
                fout.write(rec)
            cd_size = fout.tell() - cd_offset
            fout.write(
                struct.pack(
                    "<IHHHHIIH",
                    0x06054B50,
                    0,
                    0,
                    len(cd_records),
                    len(cd_records),
                    cd_size,
                    cd_offset,
                    0,
                )
            )


def verify_apk(apk_path: str) -> None:
    bad = []
    count = 0
    with open(apk_path, "rb") as f, zipfile.ZipFile(apk_path, "r") as z:
        for info in z.infolist():
            if info.compress_type == 0 and info.filename.endswith(".so"):
                count += 1
                f.seek(info.header_offset)
                _, _, _, _, _, _, _, _, _, fnlen, exlen = struct.unpack("<IHHHHHIIIHH", f.read(30))
                data_offset = info.header_offset + 30 + fnlen + exlen
                if data_offset % ALIGN != 0:
                    bad.append((info.filename, data_offset, data_offset % ALIGN))
    if bad:
        for name, off, rem in bad:
            print(f"MISALIGNED: {name} offset={off} mod {ALIGN}={rem}", file=sys.stderr)
        sys.exit(1)
    print(f"OK: {count} stored .so entries verified {ALIGN}-byte aligned in {apk_path}")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--verify":
        verify_apk(sys.argv[2])
    elif len(sys.argv) == 3:
        align_apk(sys.argv[1], sys.argv[2])
        verify_apk(sys.argv[2])
    else:
        print(f"Usage: {sys.argv[0]} <src.apk> <dst.apk> | --verify <apk>", file=sys.stderr)
        sys.exit(2)
