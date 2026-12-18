#!/usr/bin/env python3
"""Check the built APK's JNI ABI, reflective factory and explicit wipe calls."""
import argparse
import hashlib
import json
import re
import struct
import subprocess
import tempfile
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BRIDGE = "Lorg/pqvault/app/NativeBridge;"
BYTES_TO_HANDLE = "([B)J"
HANDLE_STRING_TO_VOID = "(JLjava/lang/String;)V"
NATIVE = {
    "pqcCreateKeys": "([B)[B", "pqcUnlockKeys": "([B[B)J",
    "pqcKeyFingerprints": "(J)[B", "pqcCloseKeys": "(J)V",
    "create": "(J)J", "unlock": "([BJ)J", "snapshot": "(J)Ljava/lang/String;",
    "upsert": HANDLE_STRING_TO_VOID, "remove": HANDLE_STRING_TO_VOID,
    "reveal": "(JLjava/lang/String;)[B", "generatePassword": "(II)[B",
    "addCategory": "(JLjava/lang/String;)Ljava/lang/String;",
    "upsertCategory": HANDLE_STRING_TO_VOID, "save": "(J)[B", "close": "(J)V",
    "share": "(J[B[B[B)[B", "receiveShare": "([B[B[B[BJ)J",
}
WIPE = {
    "NativeSessionLease": {"beginPassword": BYTES_TO_HANDLE, "finishPassword": "([B)V", "invalidatePending": "()V", "lock": "()J"},
    "SecretBuffer": {"clear": "()V", "complete": "(J[B)Z"},
    "PasswordClipboard": {"copy": "([B)Z"},
    "VaultViewModel": {"preparePqcKeys": "([B)V", "verifyPqcKeys": "([B)V", "unlock": "([B)V",
                       "hideSecret": "()V", "lock": "()V"},
    "VaultSessionSaver": {"snapshot": "(JJ)[B"},
}
ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
ELF_LAYOUT = {2: ("Q", 32, 54, 56, 48), 1: ("I", 28, 42, 32, 28)}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_elf(data, abi):
    elf_class, machine = ABIS[abi]
    require(len(data) >= 64 and data[:6] == b"\x7fELF" + bytes((elf_class, 1)), "Invalid ELF class/byte order: " + abi)
    require(struct.unpack_from("<HH", data, 16) == (3, machine), "Invalid ELF type/machine: " + abi)
    width, header_at, count_at, row_size, alignment_at = ELF_LAYOUT[elf_class]
    offset = struct.unpack_from("<" + width, data, header_at)[0]
    size, count = struct.unpack_from("<HH", data, count_at)
    require(size == row_size and 0 < count <= 128 and offset + size * count <= len(data), "Invalid ELF program headers")
    loads = [struct.unpack_from("<" + width, data, at + alignment_at)[0]
             for at in range(offset, offset + size * count, size) if struct.unpack_from("<I", data, at)[0] == 1]
    require(loads and all(a >= 16384 and a & (a - 1) == 0 for a in loads), "Native LOAD alignment below 16 KiB")


def native_self_test():
    rejected = 0
    for abi, (elf_class, machine) in ABIS.items():
        width, header_at, count_at, row_size, alignment_at = ELF_LAYOUT[elf_class]
        data = bytearray(64 + row_size)
        data[:6] = b"\x7fELF" + bytes((elf_class, 1))
        struct.pack_into("<HH", data, 16, 3, machine)
        struct.pack_into("<" + width, data, header_at, 64)
        struct.pack_into("<HH", data, count_at, row_size, 1)
        struct.pack_into("<I", data, 64, 1)
        struct.pack_into("<" + width, data, 64 + alignment_at, 16384)
        check_elf(data, abi)
        wrong_machine = bytearray(data); struct.pack_into("<H", wrong_machine, 18, 0)
        unaligned = bytearray(data); struct.pack_into("<" + width, unaligned, 64 + alignment_at, 4096)
        for damaged in (data[:63], data[:-1], wrong_machine, unaligned):
            try: check_elf(damaged, abi)
            except ValueError: rejected += 1
            else: raise AssertionError("Invalid ELF accepted: " + abi)
    return rejected


def check_exports(library):
    with tempfile.TemporaryDirectory(prefix="pqvault-apk-abi-") as temp:
        path = Path(temp) / "libpqvault_ffi.so"; path.write_bytes(library)
        symbols = subprocess.run(["nm", "-D", "--defined-only", str(path)], check=True, capture_output=True, text=True).stdout
        exported = {line.split()[-1].split("@")[0] for line in symbols.splitlines() if line.split()}
        for name in NATIVE:
            require("Java_org_pqvault_app_NativeBridge_" + name in exported, "Native export missing: " + name)
        expected = {"Java_org_pqvault_app_NativeBridge_" + name for name in NATIVE}
        require({name for name in exported if name.startswith("Java_org_pqvault_app_NativeBridge_")} == expected,
                "Unexpected NativeBridge export")


def verify_native(apk, abis):
    infos = [i for i in apk.infolist() if re.fullmatch(r"lib/[^/]+/[^/]+\.so", i.filename)]
    require(infos and len(infos) <= 32 and all(i.file_size <= 64 * 1024 * 1024 for i in infos)
            and sum(i.file_size for i in infos) <= 256 * 1024 * 1024, "APK native size bounds")
    require({i.filename.split("/")[1] for i in infos} == set(abis), "Unexpected APK ABI set")
    require(all(f"lib/{abi}/libpqvault_ffi.so" in apk.namelist() for abi in abis), "Native vault library missing")
    for info in infos:
        library = apk.read(info); check_elf(library, info.filename.split("/")[1])
        if info.filename.endswith("/libpqvault_ffi.so"): check_exports(library)


def uleb(data, offset):
    value = 0
    for shift in range(0, 35, 7):
        require(offset < len(data), "Truncated DEX integer")
        byte = data[offset]; offset += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, offset
    raise ValueError("Oversized DEX integer")


def encode(value, width=None):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128); value >>= 7
    result.append(value)
    # Preserve class-data offsets when a test clears a flag that shortens ULEB128.
    if width is not None:
        while len(result) < width:
            result[-1] |= 128
            result.append(0)
    return result


def repair(data):
    data[12:32] = hashlib.sha1(data[32:]).digest()  # DEX format signature, not vault crypto.
    struct.pack_into("<I", data, 8, zlib.adler32(data[12:]) & 0xffffffff)
    return bytes(data)


WIDTH = [0] * 256
for start, end, width in [(0x0a,0x12,1),(0x2d,0x3d,2),(0x44,0x6d,2),(0x6e,0x72,3),(0x74,0x78,3),(0x7b,0x8f,1),(0x90,0xaf,2),(0xb0,0xcf,1),(0xd0,0xe2,2)]:
    for op in range(start, end + 1): WIDTH[op] = width
for op, width in {0:1,1:1,2:2,3:3,4:1,5:2,6:3,7:1,8:2,9:3,0x13:2,0x14:3,0x15:2,0x16:2,0x17:3,0x18:5,0x19:2,0x1a:2,0x1b:3,0x1c:2,0x1d:1,0x1e:1,0x1f:2,0x20:2,0x21:1,0x22:2,0x23:2,0x24:3,0x25:3,0x26:3,0x27:1,0x28:1,0x29:2,0x2a:3,0x2b:3,0x2c:3,0xfa:4,0xfb:4,0xfc:3,0xfd:3,0xfe:2,0xff:2}.items():
    WIDTH[op] = width


class Dex:
    def __init__(self, data):
        self.data = data
        require(data[:4] == b"dex\n" and len(data) >= 112, "Not a DEX file")
        require(self.u32(32) == len(data) and self.u32(40) == 0x12345678, "Invalid DEX header")
        require(data[12:32] == hashlib.sha1(data[32:]).digest(), "DEX signature mismatch")
        require(self.u32(8) == zlib.adler32(data[12:]) & 0xffffffff, "DEX checksum mismatch")
        def table(at, width):
            size, offset = self.u32(at), self.u32(at+4)
            require(size <= 1_000_000 and offset + size * width <= len(data), "Invalid DEX table bounds")
            return [offset + i*width for i in range(size)]
        self.string_offsets = []
        self.strings = []
        for at in table(56, 4):
            _, begin = uleb(data, self.u32(at))
            end = data.find(b"\0", begin)
            require(end >= begin, "Truncated DEX string")
            self.string_offsets.append(begin)
            self.strings.append(data[begin:end].decode("utf-8", errors="replace"))
        self.types = [self.strings[self.u32(at)] for at in table(64, 4)]
        protos = []
        for at in table(72, 12):
            args, offset = [], self.u32(at+8)
            if offset:
                count = self.u32(offset)
                require(count <= 65535 and offset+4+count*2 <= len(data), "Invalid DEX parameters")
                args = [self.types[self.u16(offset+4+i*2)] for i in range(count)]
            protos.append("("+"".join(args)+")"+self.types[self.u32(at+4)])
        self.refs = [(self.types[self.u16(at)], self.strings[self.u32(at+4)], protos[self.u16(at+2)]) for at in table(88, 8)]
        self.classes = {}; self.methods = {}
        for at in table(96, 32):
            owner, offset = self.types[self.u32(at)], self.u32(at+24)
            self.classes[owner] = []
            if offset: self.read_class_data(owner, offset)

    def read_class_data(self, owner, offset):
        counts = []
        for _ in range(4):
            value, offset = uleb(self.data, offset); counts.append(value)
        require(sum(counts) <= 1_000_000, "Oversized DEX class data")
        for _ in range(counts[0]+counts[1]):
            _, offset = uleb(self.data, offset); _, offset = uleb(self.data, offset)
        for count in counts[2:]:
            index = 0
            for _ in range(count):
                delta, offset = uleb(self.data, offset); index += delta
                flags_at = offset
                flags, offset = uleb(self.data, offset)
                code, offset = uleb(self.data, offset)
                require(index < len(self.refs) and self.refs[index][0] == owner, "Invalid DEX method index")
                self.methods[index] = (flags, code, flags_at)
                self.classes[owner].append(index)

    def u32(self, at): return struct.unpack_from("<I", self.data, at)[0]
    def u16(self, at): return struct.unpack_from("<H", self.data, at)[0]

    def invokes(self, index):
        code = self.methods[index][1]
        if not code: return []
        count, start = self.u32(code+12), code+16
        require(start+count*2 <= len(self.data), "Invalid DEX code bounds")
        result = []; pc = 0
        while pc < count:
            at = start+pc*2; word = self.u16(at); op = word & 255
            size = WIDTH[op]
            if word == 0x0100: size = 4+self.u16(at+2)*2
            elif word == 0x0200: size = 2+self.u16(at+2)*4
            elif word == 0x0300: size = 4+(self.u16(at+2)*self.u32(at+4)+1)//2
            require(size and pc+size <= count, f"Unsupported/truncated DEX opcode {op:#x}")
            if op in (*range(0x6e,0x73), *range(0x74,0x79), 0xfa,0xfb):
                target = self.u16(at+2)
                require(target < len(self.refs), "Invalid DEX invoke")
                result.append((at, size, target))
            pc += size
        return result


MAPPING_METHOD = re.compile(r"\s+(?:\d+:\d+:)?\S+ ([^ (]+)\([^)]*\)(?::\d+){0,2} -> (\S+)\s*$")


def mapping(path):
    classes = {}; methods = {}; current = None
    with path.open() as source:
        for line in source:
            if line and not line[0].isspace() and " -> " in line and line.rstrip().endswith(":"):
                original, renamed = line.strip()[:-1].split(" -> ")
                current = original if original.startswith("org.pqvault.app.") else None
                if current: classes[current] = "L"+renamed.replace(".","/")+";"
            elif current:
                match = MAPPING_METHOD.match(line)
                if match: methods.setdefault((current,match[1]),set()).add(match[2])
    return classes, methods


def mapping_self_test():
    for prefix in ("", "1:2:"):
        for suffix in ("", ":7", ":7:8"):
            match = MAPPING_METHOD.match(f"    {prefix}void hideSecret(int, byte[]){suffix} -> a\n")
            assert match and match.groups() == ("hideSecret", "a")
    assert not MAPPING_METHOD.match("    void hideSecret():7:8:9 -> a")


class Contract:
    def __init__(self, dexes, names):
        self.dexes = dexes; self.names, self.renamed = names
        self.defs = {dex.refs[index]:(dex,index) for dex in dexes for index in dex.methods}
    def find(self, short, name, signature):
        original = "org.pqvault.app."+short
        require(original in self.names, "R8 mapping missing "+original)
        # Preserved wipe methods can take obfuscated app-owned parameter classes.
        signature = re.sub(r"Lorg/pqvault/app/[^;]+;", lambda match:
                           self.names.get(match[0][1:-1].replace("/", "."), match[0]), signature)
        for renamed in self.renamed.get((original,name), {name}):
            found = self.defs.get((self.names[original],renamed,signature))
            if found: return found
        raise ValueError("Preserved method missing: "+original+"."+name+signature)
    def fills(self, method):
        queue = [method]; seen = set()
        while queue:
            dex, index = queue.pop()
            key = dex.refs[index]
            if key in seen: continue
            seen.add(key)
            require(len(seen) < 10000, "Unexpectedly large wipe call graph")
            for _,_,target in dex.invokes(index):
                ref = dex.refs[target]
                if ref[0] == "Ljava/util/Arrays;" and ref[1] == "fill" and ref[2] in ("([BB)V","([BIIB)V"):
                    return True
                if ref in self.defs: queue.append(self.defs[ref])
        return False
    def validate(self):
        methods = {name:(dex,index) for (owner,name,_), (dex,index) in self.defs.items() if owner == BRIDGE}
        require(methods, "NativeBridge exact JNI class is missing")
        for name,signature in NATIVE.items():
            found = self.defs.get((BRIDGE,name,signature))
            require(found is not None and found[0].methods[found[1]][0] & 0x100, "Native JNI method missing/renamed: "+name)
        actual = {(name,signature) for (owner,name,signature),(dex,index) in self.defs.items()
                  if owner == BRIDGE and dex.methods[index][0] & 0x100}
        require(actual == set(NATIVE.items()), "Unexpected native JNI method/signature")
        require(not any(name.startswith("org.pqvault.app.PqcTestVaultNative") for name in self.names)
                and not any("PqcTestVaultNative" in owner for dex in self.dexes for owner in dex.classes),
                "Test helper in production APK")
        clinit = self.defs.get((BRIDGE,"<clinit>","()V"))
        require(clinit and any(clinit[0].refs[target] == ("Ljava/lang/System;","loadLibrary","(Ljava/lang/String;)V") for _,_,target in clinit[0].invokes(clinit[1])), "JNI library initialization missing")
        ctor = self.find("VaultViewModel","<init>","(Landroid/app/Application;)V")
        require(ctor[0].methods[ctor[1]][0] & 1, "Application constructor is not public")
        for cls, methods in WIPE.items():
            for name,signature in methods.items():
                require(self.fills(self.find(cls,name,signature)), "Byte-array wipe call missing: "+cls+"."+name)
        return {"jni_methods":len(NATIVE),"public_view_model_constructor":True,
                "wipe_methods":sum(map(len,WIPE.values())),"test_helpers_excluded":True}


def self_test(dexes, names):
    mapping_self_test()
    native_self_test()
    good = Contract(dexes,names); good.validate()
    native = good.defs[(BRIDGE,"create","(J)J")]
    ctor = good.find("VaultViewModel","<init>","(Landroid/app/Application;)V")
    wipe = good.find("NativeSessionLease","invalidatePending","()V")
    cases = []
    dex,_ = native
    data = bytearray(dex.data); at = dex.string_offsets[dex.strings.index(BRIDGE)]
    data[at:at+len(BRIDGE)] = BRIDGE.replace("NativeBridge","NativeBridgf").encode()
    cases.append((dex,data,"NativeBridge"))
    for method, flag, expected in [(native,0x100,"Native JNI"),(ctor,1,"Application constructor")]:
        dex,index = method; data=bytearray(dex.data)
        flags,_,at=dex.methods[index]; _,end=uleb(data,at)
        changed=encode(flags & ~flag, end-at)
        require(len(changed)==end-at,"Mutation changes integer width")
        data[at:end]=changed; cases.append((dex,data,expected))
    # Remove the required new unlock declaration without damaging DEX framing.
    dex,index = good.defs[(BRIDGE,"unlock","([BJ)J")]
    data = bytearray(dex.data)
    struct.pack_into("<I", data, dex.u32(92)+index*8+4, dex.strings.index("snapshot"))
    cases.append((dex,data,"Native JNI method missing/renamed: unlock"))
    # Give package unlock the valid but incorrect create(J)J prototype.
    dex,index = good.defs[(BRIDGE,"pqcUnlockKeys","([B[B)J")]
    data = bytearray(dex.data)
    _,create_index = good.defs[(BRIDGE,"create","(J)J")]
    struct.pack_into("<H", data, dex.u32(92)+index*8+2, dex.u16(dex.u32(92)+create_index*8+2))
    cases.append((dex,data,"Native JNI method missing/renamed: pqcUnlockKeys"))
    for method in (wipe,
                   good.find("NativeSessionLease", "finishPassword", "([B)V"),
                   *(good.find("VaultViewModel", name, "([B)V")
                     for name in ("preparePqcKeys", "verifyPqcKeys", "unlock"))):
        dex,index=method; data=bytearray(dex.data)
        for at,size,target in dex.invokes(index):
            ref=dex.refs[target]
            if (ref[0]=="Ljava/util/Arrays;" and ref[1]=="fill") or (ref in good.defs and good.fills(good.defs[ref])):
                data[at:at+size*2]=b"\0"*(size*2)
        cases.append((dex,data,"Byte-array wipe"))
    for replaced,data,expected in cases:
        mutated=[Dex(repair(data)) if dex is replaced else dex for dex in dexes]
        try: Contract(mutated,names).validate()
        except ValueError as error:
            require(expected in str(error), "Mutation failed for wrong reason: "+str(error))
        else: raise ValueError("Verifier accepted mutation: "+expected)
    return len(cases)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk",type=Path)
    parser.add_argument("--mapping",type=Path,required=True)
    parser.add_argument("--self-test",action="store_true")
    parser.add_argument("--abis", nargs="+", choices=ABIS, default=list(ABIS))
    args=parser.parse_args()
    with zipfile.ZipFile(args.apk) as apk:
        infos=[i for i in apk.infolist() if re.fullmatch(r"classes\d*\.dex",i.filename)]
        require(infos and len(infos)<=16 and all(i.file_size<=64*1024*1024 for i in infos) and sum(i.file_size for i in infos)<=256*1024*1024,"APK DEX size bounds")
        dexes=[Dex(apk.read(i)) for i in infos]
        notice=(ROOT/"android/app/src/main/res/raw/pq_icon_licenses.txt").read_bytes()
        require(any(apk.read(i)==notice for i in apk.infolist() if i.file_size==len(notice)), "Offline icon license notices missing")
        require(not any("readonly-test" in n or "legacy-icons" in n for n in apk.namelist()),"Test fixtures in production APK")
        verify_native(apk, args.abis)
    names=mapping(args.mapping)
    result=Contract(dexes,names).validate()
    if args.self_test:
        result["rejected_artifact_mutations"]=self_test(dexes,names)
        result["rejected_native_mutations"]=native_self_test()
    result["native_abis"] = sorted(set(args.abis))
    result["native_16k_alignment"] = True
    resources=subprocess.run(["bash",str(ROOT/"scripts/aapt2"),"dump","resources",str(args.apk.resolve())],check=True,capture_output=True,text=True).stdout
    for name in ["key","lock","folder","file","browser","mail","bank","gamepad"]:
        require("drawable/pq_icon_"+name in resources,"Selectable icon resource missing: "+name)
    for name in ["discord","steam"]:
        require("drawable/pq_icon_"+name not in resources,"Removed brand icon resource present: "+name)
    result["offline_notices_and_icons"]=True
    print(json.dumps(result,sort_keys=True))


if __name__=="__main__":
    main()
