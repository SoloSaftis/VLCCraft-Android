#!/usr/bin/env -S python3 -B
# SPDX-License-Identifier: GPL-2.0-or-later
"""Build, sign and inspect separate Android TV packages. Never publish."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile
from release_inputs import ANDROID, ROOT, WORK, SDK, NDK, TARGET, public_checkout, contrib, digest, version

ABIS = ('armeabi-v7a', 'arm64-v8a')
PERMISSIONS = {'android.permission.' + name for name in (
    'INTERNET', 'READ_EXTERNAL_STORAGE', 'MANAGE_EXTERNAL_STORAGE', 'READ_MEDIA_VIDEO',
    'READ_MEDIA_AUDIO', 'ACCESS_NETWORK_STATE', 'ACCESS_WIFI_STATE', 'CHANGE_WIFI_MULTICAST_STATE',
    'WRITE_EXTERNAL_STORAGE', 'FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_MEDIA_PLAYBACK',
)} | {'com.android.providers.tv.permission.WRITE_EPG_DATA'}


def require(ok, reason):
    if not ok:
        raise SystemExit(reason)


def output(*cmd):
    return subprocess.check_output(cmd, text=True, cwd=ANDROID)


def signer(prefix):
    params = []
    for suffix in ('KEYSTORE', 'PASSWORD_FILE'):
        name = prefix + '_' + suffix
        value = os.getenv(name)
        require(value and Path(value).is_absolute(), 'Set ' + name + ' to an absolute filename')
        file = Path(value).resolve()
        require(file.is_file() and ROOT not in file.parents, name + ' must be a file outside the checkout')
        require(prefix != 'RELEASE' or 'vlccraft-probe' not in file.parts, 'Development signing path refused')
        params.append(str(file))
    return ['--ks', params[0], '--ks-pass', 'file:' + params[1]]


def signing(*args):
    # Do not echo signer arguments or diagnostics containing private filenames.
    result = subprocess.run(['apksigner', *args], stdin=subprocess.DEVNULL,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    require(result.returncode == 0, 'Signing failed. Check key files, passwords and signer count.')


def sign(unsigned, apk, keys):
    signing('sign', *keys, '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'true',
            '--v3-signing-enabled', 'true', '--v4-signing-enabled', 'false', '--out', apk, unsigned)
    result = output('apksigner', 'verify', '--verbose', '--print-certs', apk)
    for scheme in (2, 3):
        require(re.search(fr'Verified using v{scheme} .*: true', result), 'Signature verification failed')
    return fingerprint(result)


def fingerprint(result):
    matches = re.findall(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})', result)
    require(len(matches) == 1 and 'Signer #2 certificate' not in result, 'Unexpected signing identity')
    return matches[0]


def inspect(apk, abi, objects, report):
    subprocess.run(['zipalign', '-c', '-P', '16', '4', apk], check=True)
    badging = output('aapt', 'dump', 'badging', apk)
    xml = output('aapt', 'dump', 'xmltree', apk, 'AndroidManifest.xml')
    name, code = version()
    require(f"name='io.github.solosaftis.vlccraft' versionCode='{code}' versionName='{name}'" in badging
            and "sdkVersion:'26'" in badging and "targetSdkVersion:'35'" in badging, 'Unexpected manifest')
    require('android:testOnly' not in xml and re.search(r'android:debuggable.*=\(type 0x12\)0x0\n', xml),
            'Debug or test manifest')
    exported = re.findall(r'android:exported.*\)(0x\w+)', xml)
    permissions = re.findall(r"uses-permission[^:]*: name='([^']+)'", badging)
    components = re.findall(r'E: (?:activity|service|receiver|provider|activity-alias) \(line=\d+\)', xml)
    require(exported == ['0x0'] * 3 + ['0xffffffff'] and len(components) == 4
            and "leanback-launchable-activity: name='io.github.solosaftis.vlccraft.TV'" in badging
            and set(permissions) == PERMISSIONS and len(permissions) == len(PERMISSIONS),
            'Review exported components and permissions')
    report.write_text(badging + '\n' + xml)
    libs = {'libvlc.so', 'libc++_shared.so', 'libcraft.so', 'libaacs.so'}
    if objects:
        libs.add('libcraftobjects.so')
    common = {}
    with ZipFile(apk) as z:
        entries = set(z.namelist())
        require(len(entries) == len(z.namelist()), 'Duplicate ZIP entry')
        require({p for p in entries if p.startswith('lib/')} == {f'lib/{abi}/{lib}' for lib in libs},
                'Unexpected native libraries')
        require(z.read('assets/COPYING.GPLv3') == (ROOT / 'COPYING.GPLv3').read_bytes(), 'GPLv3 missing')
        require({'assets/libaacs-LICENSE.txt', 'assets/THIRD-PARTY-NOTICES.txt', 'assets/CREDITS.md',
                 'assets/COPYING', 'assets/COPYING.LIB'} <= entries, 'Missing licences or credits')
        require(('assets/oadec-LICENSE.txt' in entries) == objects, 'Wrong object renderer notices')
        for entry in entries:
            require(not re.search(r'(?i)(keydb\.cfg|\.(keystore|p12|jks|key|pem)|test-fixtures?)$', entry),
                    'Review packaged file ' + entry)
            checksum = hashlib.sha256()
            with z.open(entry) as stream:
                carry = b''
                while chunk := stream.read(1024 * 1024):
                    checksum.update(chunk)
                    data = carry + chunk
                    require(not re.search(rb'/(?:home|Users)/[\w.-]+/|-----BEGIN [ A-Z]*PRIVATE KEY-----\r?\n', data),
                            'Review private data in ' + entry)
                    carry = data[-4096:]
            if not entry.startswith('lib/'):
                common[entry] = checksum.digest()
    return common


def record(dest, abi, rehearsal):
    config = (contrib(abi) / 'ffmpeg/vlc_build/config.h').read_text()
    require('#define CONFIG_NONFREE 0\n' in config, 'Review FFmpeg configuration')
    flags = [s for s in config.splitlines() if s.startswith('#define ')]
    text = re.sub(r'/(?:home|Users)/[\w.-]+/[^\s\'"]*?/(?=contrib/|android/)', '/src/', '\n'.join(flags))
    text = text.replace(str(ROOT), '/src').replace(str(NDK), '/ndk')
    require(not re.search(r'/(home|Users)/', text), 'Private FFmpeg build path')
    (dest / f'ffmpeg-{abi}.txt').write_text(text + '\n')
    maps = {'bridge': WORK / 'bridge' / abi / 'bridge.map', 'aacs': WORK / 'aacs' / abi / 'aacs.map'}
    if not rehearsal:
        maps['engine'] = WORK / f'engine-{abi}.map'
        modules = ROOT / f'build-android-{TARGET[abi]}/ndk/libvlcjni-modules.c'
        names = sorted(set(re.findall(r'vlc_entry__(\w+)', modules.read_text())))
        require(names, 'Missing VLC modules')
        (dest / f'modules-{abi}.txt').write_text('\n'.join(names) + '\n')
    for label, path in maps.items():
        with path.open() as stream:
            members = sorted({match[1] for line in stream
                              if (match := re.search(r'([\w+.-]+\.a\([^()\n]+\)):', line))})
        require(members and all('/home/' not in m for m in members), 'Missing or unsafe link map')
        (dest / f'{label}-{abi}.txt').write_text('\n'.join(members) + '\n')


def checksums(folder):
    lines = [f'{digest(f)}  {f.name}\n' for f in sorted(folder.iterdir()) if f.is_file()]
    (folder / 'SHA256SUMS').write_text(''.join(lines))
    subprocess.run(['sha256sum', '--quiet', '-c', 'SHA256SUMS'], cwd=folder, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rotate', choices=ABIS)
    parser.add_argument('--personal', action='store_true', help='private build from the internal checkout')
    parser.add_argument('--package-only', action='store_true', help='rehearsal with cached native code')
    args = parser.parse_args()
    require(os.getenv('VLCCRAFT_OBJECTS') in ('0', '1'), 'Explicitly set VLCCRAFT_OBJECTS=0 or 1')
    require(os.getenv('JOBS', '5') in ('1', '2', '3', '4', '5'), 'Set JOBS between 1 and 5')
    require(not WORK.is_symlink(), 'Use a local .work directory')
    WORK.mkdir(exist_ok=True)
    os.environ['TMPDIR'] = str(WORK)
    objects = os.environ['VLCCRAFT_OBJECTS'] == '1'
    require(not any(os.getenv(k) for k in ('VLCCRAFT_BD_SDK', 'VLCCRAFT_DVD_SDK', 'VLC_TARBALLS')),
            'External SDK or alternate contrib cache refused')
    keys = signer('RELEASE')
    old = signer('OLD') if args.rotate else None
    java = Path(os.getenv('JAVA_HOME', WORK / 'jdk'))
    os.environ['PATH'] = f"{java}/bin:{SDK}/build-tools/35.0.0:" + os.environ['PATH']
    os.environ['CARGO_BUILD_JOBS'] = os.getenv('JOBS', '5')
    name = 'VLCCraft-Android-TV-' + version()[0]
    if args.personal:
        name += '-personal'
    if args.package_only:
        name += '-rehearsal'
    else:
        if args.personal:
            require((ANDROID / 'publish-public.sh').exists(), 'Use the internal checkout for personal builds')
            require(not output('git', 'status', '--porcelain'), 'A personal build requires a clean checkout')
        else:
            public_checkout()
        for path in [WORK / 'engine', WORK / 'objects', WORK / 'libvlcjni', WORK / 'libaacs-source',
                     *ROOT.glob('build-android-*'), *ROOT.glob('contrib/*-linux-android*')]:
            require(not path.exists(), 'Full releases require a fresh checkout without native outputs')
    dest = WORK / (name + ('-objects' if objects else '-standard'))
    require(not dest.exists(), 'Move the previous output before repeating this build')
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        stage = Path(tmp)
        bundle = stage / 'result'
        public = bundle / ('rehearsal' if args.package_only else 'personal' if args.personal else 'public')
        public.mkdir(parents=True)
        env = {k: v for k, v in os.environ.items() if not k.startswith(('RELEASE_', 'OLD_'))}
        env['VLCCRAFT_UNSIGNED_DIR'] = tmp
        if not args.package_only and not args.personal and not objects:
            subprocess.run([ANDROID / 'build-objects.sh', '--sources'], env=env, check=True)
        cmd = [ANDROID / 'build-tv.sh', 'both']
        if args.package_only:
            cmd.append('--package-only')
        subprocess.run(cmd, env=env, check=True)
        compiler = NDK / 'toolchains/llvm/prebuilt/linux-x86_64/bin/clang'
        info = [name, 'VLCCRAFT_OBJECTS=' + str(int(objects)), output('git', 'rev-parse', 'HEAD'),
                output('javac', '-version'), output(compiler, '--version').splitlines()[0],
                (NDK / 'source.properties').read_text(), (SDK / 'build-tools/35.0.0/source.properties').read_text(),
                'Android SDK 35', output('rustc', '+nightly', '--version') if objects else 'Rust disabled']
        (public / 'BUILD.txt').write_text('\n'.join(info) + '\n')
        common = cert = None
        for abi in ABIS:
            apk = public / f'{name}-{abi}.apk'
            signed = sign(stage / (abi + '.apk'), apk, keys)
            content = inspect(apk, abi, objects, public / f'manifest-{abi}.txt')
            require(cert is None or (cert == signed and common == content), 'ABI signing or shared content mismatch')
            cert, common = signed, content
            record(public, abi, args.package_only)
        with ZipFile(apk) as z:
            notices = 'THIRD-PARTY-NOTICES.txt'
            with z.open('assets/' + notices) as src, (public / notices).open('wb') as out:
                shutil.copyfileobj(src, out)
        (public / 'CERTIFICATE-SHA256.txt').write_text(cert + '\n')
        shutil.copyfile(ROOT / 'COPYING.GPLv3', public / 'COPYING.GPLv3')
        if old:
            private = bundle / 'migration'
            private.mkdir()
            lineage = private / 'lineage.bin'
            signing('rotate', '--out', lineage, '--old-signer', *old, '--set-installed-data', 'true',
                    '--set-shared-uid', 'false', '--set-permission', 'false', '--set-rollback', 'false',
                    '--set-auth', 'false', '--new-signer', *keys)
            abi = args.rotate
            apk = private / f'{name}-{abi}-migration.apk'
            rotated = sign(stage / (abi + '.apk'), apk, [*old, '--next-signer', *keys, '--lineage', lineage,
                                                         '--rotation-min-sdk-version', '28'])
            previous = fingerprint(output('apksigner', 'verify', '--print-certs', '--min-sdk-version', '26',
                                          '--max-sdk-version', '27', apk))
            require(previous != cert and rotated == cert, 'Wrong rotation identities')
            require(inspect(apk, abi, objects, private / 'manifest.txt') == common, 'Rotation content mismatch')
            checksums(private)
        if not args.package_only and not args.personal:
            subprocess.run([ANDROID / 'source-release.py', public], env=env, check=True)
        checksums(public)
        bundle.rename(dest)
    print('Verified ' + dest.name + '/' + public.name)


if __name__ == '__main__':
    main()
