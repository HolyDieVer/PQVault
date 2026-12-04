"""Install pinned official Google build inputs under .tools; no system file edits.

On ARM, install signed Arch qemu-user/android-tools packages and the verified
x86_64 loader archives separately as documented in DEVELOPMENT.md.
"""
import hashlib
from pathlib import Path
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / ".tools"
DOWNLOADS = TOOLS / "downloads"
DOWNLOADS.mkdir(parents=True, exist_ok=True)

# Official repository2-1.xml archive checksums, inspected on 2026-12-04.
ARCHIVES = [
    ("platform-35_r02.zip", "0bb560a90a7a2cbd0dd8348224d518b638fe7949", "android-35", "sdk/platforms/android-35"),
    ("build-tools_r35_linux.zip", "2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc", "android-15", "sdk/build-tools/35.0.0"),
    ("android-ndk-r27d-linux.zip", "22105e410cf29afcf163760cc95522b9fb981121", "android-ndk-r27d", "ndk/android-ndk-r27d"),
]

for filename, expected, top, destination in ARCHIVES:
    archive = DOWNLOADS / filename
    if not archive.exists():
        print("Download", filename, flush=True)
        urllib.request.urlretrieve("https://dl.google.com/android/repository/" + filename, archive)
    with archive.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha1").hexdigest()
    if actual != expected:
        raise SystemExit("Official checksum mismatch: " + filename)
    target = TOOLS / destination
    if not target.exists():
        staging = TOOLS / "unpacked" / Path(filename).stem
        with zipfile.ZipFile(archive) as bundle:
            for member in bundle.infolist():
                path = Path(member.filename)
                if path.is_absolute() or ".." in path.parts:
                    raise SystemExit("Unsafe archive member")
            bundle.extractall(staging)
            for member in bundle.infolist():
                extracted = staging / member.filename
                mode = (member.external_attr >> 16) & 0o777
                if mode and extracted.exists():
                    extracted.chmod(mode & 0o755)
        target.parent.mkdir(parents=True, exist_ok=True)
        (staging / top).rename(target)
    print("Verified", filename, flush=True)

sdk = TOOLS / "sdk"
platform_tools = sdk / "platform-tools"
if Path("/usr/bin/adb").exists() and not platform_tools.exists():
    platform_tools.mkdir()
    for executable in ("adb", "fastboot"):
        (platform_tools / executable).symlink_to("/usr/bin/" + executable)
    (platform_tools / "source.properties").write_text(
        "Pkg.Desc=Android SDK Platform-Tools (Arch Linux ARM android-tools package)\nPkg.Revision=37.0.0\n"
    )
(ROOT / "android/local.properties").write_text("sdk.dir=" + str(sdk) + "\n")
print("SDK:", sdk)
print("NDK:", TOOLS / "ndk/android-ndk-r27d")
