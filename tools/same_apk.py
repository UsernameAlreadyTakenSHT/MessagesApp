"""Tells whether two APKs are the same build, whoever signed them, or nobody.

    python tools/same_apk.py mine.apk theirs.apk

An APK is a zip: its files, then the signature, then the list of the files. Everything but
the signature is compared, byte for byte. To check a release, build its revision without a
key (MESSAGESAPP_KEYSTORE_PROPERTIES=none, :app:assembleRelease) and compare.
"""
import struct
import sys
import zipfile


def parts(path):
    """The files as they sit in the APK, the list of them, and what ends the zip."""
    with open(path, "rb") as f:
        data = f.read()
    end = data.rfind(b"PK\x05\x06")
    if end < 0:
        sys.exit(f"{path}: not an APK")
    size, listed = struct.unpack("<II", data[end + 12:end + 20])
    start = listed
    if data[listed - 16:listed] == b"APK Sig Block 42":
        (block,) = struct.unpack("<Q", data[listed - 24:listed - 16])
        start = listed - block - 8
    # Where the list starts is left out: the signature pushes it further.
    return data[:start], data[listed:listed + size], data[end:end + 16] + data[end + 20:]


def entries(path):
    with zipfile.ZipFile(path) as z:
        return {i.filename: (i.CRC, i.file_size, i.compress_type, i.header_offset) for i in z.infolist()}


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    one, other = sys.argv[1], sys.argv[2]
    if parts(one) == parts(other):
        print("Same build.")
        return
    a, b = entries(one), entries(other)
    for name in sorted(a.keys() | b.keys()):
        if name not in b:
            print(f"only in {one}: {name}")
        elif name not in a:
            print(f"only in {other}: {name}")
        elif a[name][:3] != b[name][:3]:
            print(f"differs: {name}")
        elif a[name] != b[name]:
            print(f"elsewhere in the file: {name}")
    sys.exit("Not the same build.")


if __name__ == "__main__":
    main()
