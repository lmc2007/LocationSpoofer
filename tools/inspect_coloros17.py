"""Read private API declarations from pulled firmware DEX files (no device changes).

Example: python tools/inspect_coloros17.py services.jar framework-location.jar --output interfaces.json
This is a declaration inventory, not proof of runtime hook compatibility.
"""
import argparse
import hashlib
import json
import struct
import zipfile
from pathlib import Path

PREFIXES = (
    "Lcom/android/server/location/provider/LocationProviderManager",
    "Lcom/android/server/location/listeners/ListenerMultiplexer;",
    "Lcom/android/server/location/LocationManagerService;",
    "Landroid/location/LocationResult;",
    "Landroid/location/LastLocationRequest;",
    "Landroid/location/LocationManagerInternal;",
    "Landroid/location/LocationManager;",
    "Landroid/location/util/identity/CallerIdentity;",
)


class Dex:
    def __init__(self, data):
        self.data = data
        if not data.startswith(b"dex\n"):
            raise ValueError("Not a standard DEX")
        count, offset = self.uints(56, 2)
        self.strings = []
        for i in range(count):
            cursor = self.uints(offset + i * 4, 1)[0]
            _, cursor = self.uleb(cursor)
            self.strings.append(data[cursor:data.index(b"\0", cursor)].decode("utf-8", "replace"))
        count, offset = self.uints(64, 2)
        self.types = [self.strings[self.uints(offset + i * 4, 1)[0]] for i in range(count)]
        count, offset = self.uints(72, 2)
        self.protos = []
        for i in range(count):
            _, result, parameters = self.uints(offset + i * 12, 3)
            args = []
            if parameters:
                n = self.uints(parameters, 1)[0]
                args = [self.types[x] for x in struct.unpack_from("<" + "H" * n, data, parameters + 4)]
            self.protos.append("(" + "".join(args) + ")" + self.types[result])
        count, offset = self.uints(80, 2)
        self.fields = []
        for i in range(count):
            owner, field_type, name = struct.unpack_from("<HHI", data, offset + i * 8)
            self.fields.append({"name": self.strings[name], "type": self.types[field_type]})
        count, offset = self.uints(88, 2)
        self.methods = []
        for i in range(count):
            owner, proto, name = struct.unpack_from("<HHI", data, offset + i * 8)
            self.methods.append({"name": self.strings[name], "descriptor": self.protos[proto]})

    def uints(self, offset, count):
        return struct.unpack_from("<" + "I" * count, self.data, offset)

    def uleb(self, cursor):
        value = shift = 0
        while True:
            byte = self.data[cursor]
            cursor += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, cursor
            shift += 7
            if shift > 35:
                raise ValueError("Invalid ULEB128")

    def selected_classes(self):
        count, offset = self.uints(96, 2)
        for i in range(count):
            index, flags, superclass, _, _, _, cursor, _ = self.uints(offset + i * 32, 8)
            name = self.types[index]
            if not name.startswith(PREFIXES):
                continue
            result = {"name": name, "super": self.types[superclass] if superclass != 0xFFFFFFFF else None,
                      "flags": flags, "fields": [], "methods": []}
            if cursor:
                sizes = []
                for _ in range(4):
                    size, cursor = self.uleb(cursor)
                    sizes.append(size)
                for category, size in enumerate(sizes):
                    item_index = 0
                    for _ in range(size):
                        diff, cursor = self.uleb(cursor)
                        item_index += diff
                        access, cursor = self.uleb(cursor)
                        if category < 2:
                            result["fields"].append(dict(self.fields[item_index], flags=access))
                        else:
                            _, cursor = self.uleb(cursor)  # code offset
                            result["methods"].append(dict(self.methods[item_index], flags=access))
            yield result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archives", nargs="+", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    report = {"inputs": [], "classes": []}
    for path in args.archives:
        report["inputs"].append({"name": path.name, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()})
        with zipfile.ZipFile(path) as archive:
            for name in archive.namelist():
                if name.endswith(".dex"):
                    for entry in Dex(archive.read(name)).selected_classes():
                        report["classes"].append(dict(entry, archive=path.name, dex=name))
    args.output.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"Captured {len(report['classes'])} class declarations in {args.output}")


if __name__ == "__main__":
    main()
