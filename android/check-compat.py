#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""Offline Android TV package audit. No ADB, installation or playback."""
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
SDK = Path(os.environ.get('ANDROID_HOME', ROOT/'.work/sdk'))
TOOLS = SDK/'build-tools/35.0.0'
NDK = Path(os.environ.get('ANDROID_NDK', SDK/'ndk/28.2.13676358'))
SYSROOT = NDK/'toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib'
PACKAGE = 'io.github.solosaftis.vlccraft'
ABIS = {'armeabi-v7a': (1, 40, 'arm-linux-androideabi'),
        'arm64-v8a': (2, 183, 'aarch64-linux-android')}
MIN_SDK = 26
PROFILES = range(MIN_SDK, 36)  # Android 8 through 15


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def output(*args):
    return subprocess.check_output(args, text=True, errors='replace')


def check_java(apk, api):
    # Direct Android framework calls only. Reviewed guards remain in the Java sources.
    guarded = {'android/media/MediaCodecInfo.isHardwareAccelerated()Z': 29,
               'android/media/MediaCodecInfo.isSoftwareOnly()Z': 29,
               'android/media/MediaExtractor.getSampleSize()J': 28,
               'android/media/MediaMetadataRetriever.getScaledFrameAtTime(JIII)Landroid/graphics/Bitmap;': 27,
               'android/media/AudioManager.getAudioDevicesForAttributes(Landroid/media/AudioAttributes;)Ljava/util/List;': 33,
               'android/media/AudioManager.getDirectPlaybackSupport(Landroid/media/AudioFormat;Landroid/media/AudioAttributes;)I': 33,
               'android/media/AudioTrack.isDirectPlaybackSupported(Landroid/media/AudioFormat;Landroid/media/AudioAttributes;)Z': 29,
               'android/os/storage/StorageVolume.getDirectory()Ljava/io/File;': 30,
               'android/os/Environment.isExternalStorageManager()Z': 30,
               # DeviceProbe, Artwork, Info and PlaybackExtras guard these by SDK_INT.
               'android/media/MediaDrm.getConnectedHdcpLevel()I': 28,
               'android/content/ContentResolver.loadThumbnail(Landroid/net/Uri;Landroid/util/Size;Landroid/os/CancellationSignal;)Landroid/graphics/Bitmap;': 29,
               'android/media/MediaCodecInfo$VideoCapabilities$PerformancePoint.<init>(III)V': 29,
               'android/media/MediaCodecInfo$VideoCapabilities$PerformancePoint.covers(Landroid/media/MediaCodecInfo$VideoCapabilities$PerformancePoint;)Z': 29,
               'android/media/MediaCodecInfo$VideoCapabilities.getSupportedPerformancePoints()Ljava/util/List;': 29,
               'android/media/MediaCodecInfo.isAlias()Z': 29,
               'android/os/PowerManager.getCurrentThermalStatus()I': 29,
               'android/provider/MediaStore.createWriteRequest(Landroid/content/ContentResolver;Ljava/util/Collection;)Landroid/app/PendingIntent;': 30,
               'android/media/AudioDescriptor.getDescriptor()[B': 31,
               'android/media/AudioDescriptor.getStandard()I': 31,
               'android/media/AudioDeviceInfo.getAudioDescriptors()Ljava/util/List;': 31,
               'android/view/Display$Mode.getAlternativeRefreshRates()[F': 31,
               'android/view/Display$Mode.getSupportedHdrTypes()[I': 34,
               'android/view/Surface.setFrameRate(FII)V': 31}
    dex = output(TOOLS/'dexdump', '-d', apk)
    calls = set(re.findall(r'invoke-[^\n]+?\}, L(android/[^;]+);\.([^:]+):([^ ]+) // method@', dex))
    require(calls, f'{apk.name}: no framework calls found')
    for owner, name, desc in calls:
        method = name+desc
        level = api.get((owner, method), api.get((owner, None), 1))
        if level > MIN_SDK:
            key = owner+'.'+method
            require(guarded.get(key) == level, f'Review API {level} call and SDK guard: {key}')


def symbols(path):
    defined, required = set(), set()
    for line in output('readelf', '--dyn-syms', '-W', path).splitlines():
        parts = line.split()
        if len(parts) < 8 or parts[4] not in ('GLOBAL', 'WEAK'):
            continue
        name = parts[7].split('@')[0]
        if parts[6] != 'UND':
            defined.add(name)
        elif parts[4] != 'WEAK':
            required.add(name)
    return defined, required


def check_native(z, abi, libs):
    elf_class, machine, triple = ABIS[abi]
    expected = {'libvlc.so','libcraft.so','libc++_shared.so','libaacs.so'}
    if f'lib/{abi}/libcraftobjects.so' in libs:
        expected.add('libcraftobjects.so')
        require('assets/oadec-LICENSE.txt' in z.namelist() and 'assets/oadec-NOTICE.txt' in z.namelist(),
                'Missing oadec license or attribution')
    require(set(libs) == {f'lib/{abi}/{name}' for name in expected},
            f'{abi}: missing, unexpected or mixed native libraries')
    with tempfile.TemporaryDirectory(dir=ROOT/'.work') as tmp:
        needed, exports, imports = set(), set(), set()
        for entry in libs:
            binary = Path(tmp)/Path(entry).name
            data = z.read(entry)
            require(data[:6] == b'\x7fELF' + bytes([elf_class,1]) and
                    struct.unpack_from('<H', data, 18)[0] == machine,
                    f'{entry}: unexpected machine type')
            binary.write_bytes(data)
            dynamic = output('readelf', '-dW', binary)
            needed.update(re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic))
            public, required = symbols(binary)
            exports.update(public)
            imports.update(required)
        require(needed and imports, f'{abi}: missing ELF import data')
        # Validate strong references against the NDK public stubs and packaged libraries.
        for level in PROFILES:
            available = exports.copy()
            for lib in needed-expected:
                stub = SYSROOT/triple/str(level)/lib
                require(stub.is_file(), f'{abi}: no API {level} stub for {lib}')
                available.update(symbols(stub)[0])
            require(not imports-available, f'{abi} API {level} unresolved: {sorted(imports-available)}')


def check_apk(apk, abi, api):
    package = PACKAGE if abi else PACKAGE+'.probe'
    main = package+('.TV' if abi else '.ProbeActivity')
    badging = output(TOOLS/'aapt', 'dump', 'badging', apk)
    for token in [f"package: name='{package}'", f"sdkVersion:'{MIN_SDK}'", "targetSdkVersion:'35'",
                  f"leanback-launchable-activity: name='{main}'",
                  "uses-feature-not-required: name='android.hardware.touchscreen'",
                  "uses-feature-not-required: name='android.hardware.usb.host'"]:
        require(token in badging, f'{apk.name}: missing {token}')
    if abi:
        require("name='android.permission.READ_EXTERNAL_STORAGE' maxSdkVersion='32'" in badging,
                f'{apk.name}: missing legacy media access declaration')
    artwork = re.search(r"^application: .*icon='([^']+)' banner='([^']+)'",badging,re.M)
    require(artwork, f'{apk.name}: missing Android TV icon or banner. Rebuild this APK.')
    with ZipFile(apk) as z:
        icon, banner = artwork.groups()
        require(icon in z.namelist() and struct.unpack_from('>II',z.read(banner),16)==(320,180),
                f'{apk.name}: bad TV launcher artwork')
        libs = [name for name in z.namelist() if name.startswith('lib/') and name.endswith('.so')]
        if abi == 'arm':
            require({entry.split('/')[1] for entry in libs} == set(ABIS), 'Incorrect ARM variants')
            for arch in ABIS:
                check_native(z, arch, [name for name in libs if name.startswith(f'lib/{arch}/')])
        elif abi:
            check_native(z,abi,libs)
        else:
            require(not libs, 'USB helper must remain ABI independent')
    check_java(apk,api)
    print(f'PASS {apk.name} Android TV static package audit, native imports API 26–35, {abi or "ABI independent"}')


def main():
    api = {}
    for cls in ET.parse(SDK/'platforms/android-35/data/api-versions.xml').iter('class'):
        owner = cls.get('name')
        if not owner.startswith('android/'):
            continue
        api[owner,None] = int(cls.get('since','1'))
        for method in cls.findall('method'):
            api[owner,method.get('name')] = int(method.get('since',cls.get('since','1')))
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument('--arm-apk', type=Path)
    args = parser.parse_args()
    if args.arm_apk:
        check_apk(args.arm_apk,'arm',api)
        return
    for abi in ABIS:
        check_apk(ROOT/f'.work/tv/VLCCraft-{abi}.apk',abi,api)
    check_apk(ROOT/'.work/probe/VLCCraft-USB-test.apk',None,api)


if __name__ == '__main__':
    main()
