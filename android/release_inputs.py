# SPDX-License-Identifier: GPL-2.0-or-later
"""Offline inputs shared by notice and corresponding source generation."""
import hashlib
import os
from pathlib import Path
import tomllib

ANDROID = Path(__file__).resolve().parent
ROOT = ANDROID.parent
WORK = ANDROID / '.work'
SDK = Path(os.getenv('ANDROID_HOME', WORK / 'sdk'))
NDK = Path(os.getenv('ANDROID_NDK', SDK / 'ndk/28.2.13676358'))
TARGET = {'arm64-v8a': 'aarch64-linux-android', 'armeabi-v7a': 'arm-linux-androideabi',
          'x86_64': 'x86_64-linux-android'}
SOURCES = [line.split() for line in (ANDROID / 'native-sources.tsv').read_text().splitlines()]


def digest(path, algorithm='sha256'):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def contrib(abi):
    base = ROOT / 'contrib' / ('contrib-android-' + TARGET[abi])
    # luac uses the same Lua source. The machine file is generated locally.
    unknown = {p.name[5:] for p in base.glob('.sum-*')} - {p for p, _, _ in SOURCES}
    unknown -= {'luac', 'meson-machinefile'}
    if unknown:
        raise SystemExit(f'Update native-sources.tsv for {sorted(unknown)}')
    if not (base / 'ssh2/COPYING').is_file():
        raise SystemExit(f'Missing contrib sources for {abi}')
    return base


def crates():
    cache = Path(os.getenv('CARGO_HOME', Path.home() / '.cargo')) / 'registry/cache'
    for package in tomllib.loads((ANDROID / 'objects/Cargo.lock').read_text())['package']:
        if 'source' not in package:
            continue
        name = package['name'] + '-' + package['version']
        files = list((WORK / 'crates').glob(name + '.crate')) or list(cache.glob('index.crates.io-*/' + name + '.crate'))
        for path in files:
            if digest(path) == package['checksum']:
                yield name, path
                break
        else:
            raise SystemExit('Missing or damaged locked crate ' + name)


def version():
    from xml.etree import ElementTree
    manifest = ElementTree.parse(ANDROID / 'tv/AndroidManifest.xml').getroot()
    ns = '{http://schemas.android.com/apk/res/android}'
    return manifest.get(ns + 'versionName'), manifest.get(ns + 'versionCode')


def public_checkout(after_build=False, rehearsal=False):
    import subprocess
    changes = subprocess.check_output(['git', 'status', '--porcelain', '--untracked-files=all'], cwd=ROOT)
    if not rehearsal and changes and not (after_build and changes == b' M po/Makefile.in.in\n'):
        raise SystemExit('A release requires a clean checkout')
    if any((ANDROID / name).exists() for name in ('publish-public.sh', 'PROGRESS.md')):
        raise SystemExit('Build releases only from the filtered public checkout')
    if not (ANDROID / 'tv/KeySource.java').is_file():
        raise SystemExit('Missing key file page')
    if not (ANDROID / 'build-aacs.sh').is_file():
        raise SystemExit('Public source must include libaacs support')
