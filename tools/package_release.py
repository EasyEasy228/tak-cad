#!/usr/bin/env python3
"""Package clean release artifacts for TAK CAD (ATAK + WinTAK) into dist/."""

import os
import shutil
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DIST = ROOT / "dist"
ATAK_DIR = ROOT / "atak-plugin"
WINTAK_DIR = ROOT / "wintak-plugin"

ATAK_EXCLUDE_DIRS = {"build", ".gradle", ".idea", ".cxx", "captures", ".kotlin", ".takdev"}
ATAK_EXCLUDE_FILES = {
    "local.properties",
    "proguard-gradle-repackage.txt",
    "android_keystore",
    ".DS_Store",
    "Thumbs.db",
}
ATAK_EXCLUDE_EXTS = {".iml", ".apk", ".aab", ".zip", ".keystore", ".jks"}

WINTAK_EXCLUDE_DIRS = {"bin", "obj", ".vs", ".idea", "TestResults", "packages"}
WINTAK_EXCLUDE_FILES = {".DS_Store", "Thumbs.db"}
WINTAK_EXCLUDE_EXTS = {".user", ".suo", ".zip", ".dll", ".exe", ".pdb"}


def add_file_posix(zf: zipfile.ZipFile, src: Path, arcname: str, executable: bool = False) -> None:
    """Write file to zip with POSIX '/' path separators and Unix permissions."""
    posix_name = arcname.replace("\\", "/")
    data = src.read_bytes()
    if executable:
        # Ensure LF line endings for shell scripts on Linux CI (TAK.gov)
        data = data.replace(b"\r\n", b"\n")
    info = zipfile.ZipInfo(posix_name)
    info.compress_type = zipfile.ZIP_DEFLATED
    mode = 0o100755 if executable else 0o100644
    info.external_attr = (mode & 0xFFFF) << 16
    info.create_system = 3  # Unix
    zf.writestr(info, data)


def add_fixtures(zip_path: Path, root: str) -> None:
    """Bundle shared CoT fixtures so parity tests pass on a clean checkout."""
    with zipfile.ZipFile(zip_path, "a", compression=zipfile.ZIP_DEFLATED) as zf:
        for f in sorted((ROOT / "docs" / "fixtures").glob("*")):
            add_file_posix(zf, f, f"{root}/docs/fixtures/{f.name}")


def build_atak_source_zip() -> Path:
    out_zip = DIST / "TakCad-atak-source.zip"
    if out_zip.exists():
        out_zip.unlink()

    file_count = 0
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for dirpath, dirnames, filenames in os.walk(ATAK_DIR):
            dirnames[:] = sorted(d for d in dirnames if d not in ATAK_EXCLUDE_DIRS)
            for fname in sorted(filenames):
                if fname in ATAK_EXCLUDE_FILES:
                    continue
                fpath = Path(dirpath) / fname
                if fpath.suffix.lower() in ATAK_EXCLUDE_EXTS:
                    continue
                rel = fpath.relative_to(ATAK_DIR).as_posix()
                arcname = f"TakCad/{rel}"
                is_exec = rel == "gradlew" or fpath.suffix == ".sh"
                add_file_posix(zf, fpath, arcname, executable=is_exec)
                file_count += 1

    add_fixtures(out_zip, "TakCad")
    print(f"[ATAK Source] {out_zip.name}: {file_count} files, {out_zip.stat().st_size:,} bytes")
    return out_zip


def copy_atak_release_apk() -> Path | None:
    apk_dir = ATAK_DIR / "app" / "build" / "outputs" / "apk" / "civ" / "release"
    apks = sorted(apk_dir.glob("*.apk"))
    if not apks:
        print("[ATAK APK] WARNING: No release APK found!")
        return None
    # Remove older APKs in dist/
    for old in DIST.glob("ATAK-Plugin-*.apk"):
        old.unlink()
    dst = DIST / apks[0].name
    shutil.copy2(apks[0], dst)
    print(f"[ATAK APK]    {dst.name}: {dst.stat().st_size:,} bytes")
    return dst


def build_wintak_release_zip() -> Path:
    core_dll = WINTAK_DIR / "TakDispatch.Core" / "bin" / "Release" / "netstandard2.0" / "TakDispatch.Core.dll"
    plugin_dll = WINTAK_DIR / "TakDispatch.WinTak" / "bin" / "Release" / "net48" / "TakDispatch.WinTak.dll"
    if not core_dll.exists() or not plugin_dll.exists():
        raise FileNotFoundError("WinTAK Release DLLs not found. Run 'dotnet build -c Release' first.")

    release_dir = DIST / "TakCad-wintak-release"
    if release_dir.exists():
        shutil.rmtree(release_dir)
    release_dir.mkdir(parents=True, exist_ok=True)

    shutil.copy2(core_dll, release_dir / core_dll.name)
    shutil.copy2(plugin_dll, release_dir / plugin_dll.name)

    readme = release_dir / "README_INSTALL.txt"
    readme.write_text(
        "TAK CAD — WinTAK Plugin (v1.0.0 Release)\n"
        "========================================\n\n"
        "Установка в WinTAK (5.8.0+):\n"
        "1. Закройте WinTAK.\n"
        "2. Скопируйте TakDispatch.WinTak.dll в папку <WinTAK>\\Plugins\\\n"
        "3. Скопируйте TakDispatch.Core.dll в корневую папку <WinTAK>\\ (рядом с WinTAK.exe).\n"
        "4. Запустите WinTAK — панель TAK CAD появится в списке плагинов и на нижней ленте.\n",
        encoding="utf-8",
    )

    out_zip = DIST / "TakCad-wintak-release.zip"
    if out_zip.exists():
        out_zip.unlink()
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for f in sorted(release_dir.iterdir()):
            add_file_posix(zf, f, f.name, executable=False)

    print(f"[WinTAK Bin]  {out_zip.name}: 3 files, {out_zip.stat().st_size:,} bytes")
    return out_zip


def build_wintak_source_zip() -> Path:
    out_zip = DIST / "TakCad-wintak-source.zip"
    if out_zip.exists():
        out_zip.unlink()

    file_count = 0
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for dirpath, dirnames, filenames in os.walk(WINTAK_DIR):
            dirnames[:] = sorted(d for d in dirnames if d not in WINTAK_EXCLUDE_DIRS)
            for fname in sorted(filenames):
                if fname in WINTAK_EXCLUDE_FILES:
                    continue
                fpath = Path(dirpath) / fname
                if fpath.suffix.lower() in WINTAK_EXCLUDE_EXTS:
                    continue
                rel = fpath.relative_to(WINTAK_DIR).as_posix()
                add_file_posix(zf, fpath, f"TakCadWinTak/{rel}", executable=False)
                file_count += 1

    add_fixtures(out_zip, "TakCadWinTak")
    print(f"[WinTAK Src]  {out_zip.name}: {file_count} files, {out_zip.stat().st_size:,} bytes")
    return out_zip


def verify_atak_zip(zip_path: Path) -> None:
    with zipfile.ZipFile(zip_path, "r") as zf:
        names = zf.namelist()
        bad_slashes = [n for n in names if "\\" in n]
        assert not bad_slashes, f"Backslashes found in zip: {bad_slashes[:5]}"
        roots = {n.split("/")[0] for n in names}
        assert roots == {"TakCad"}, f"Expected single root 'TakCad', got: {roots}"
        assert "TakCad/build.gradle" in names, "Missing TakCad/build.gradle"
        assert "TakCad/settings.gradle" in names, "Missing TakCad/settings.gradle"
        assert "TakCad/gradlew" in names, "Missing TakCad/gradlew"
        assert "TakCad/local.properties" not in names, "local.properties must NOT be in zip!"
        gw_info = zf.getinfo("TakCad/gradlew")
        gw_mode = (gw_info.external_attr >> 16) & 0o777
        assert gw_mode == 0o755, f"gradlew mode expected 0755, got {oct(gw_mode)}"
        gw_bytes = zf.read("TakCad/gradlew")
        assert b"\r\n" not in gw_bytes, "gradlew has CRLF!"
    print("[Verify]      TakCad-atak-source.zip passed all TAK.gov structure checks!")


if __name__ == "__main__":
    DIST.mkdir(parents=True, exist_ok=True)
    atak_zip = build_atak_source_zip()
    verify_atak_zip(atak_zip)
    copy_atak_release_apk()
    build_wintak_release_zip()
    build_wintak_source_zip()
