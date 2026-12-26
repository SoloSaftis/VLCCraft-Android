#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""Run after native builds. Include the union, including build-only dependencies."""
import html
import os
import re
import subprocess
import sys
import tarfile
from release_inputs import WORK, SOURCES, NDK, contrib, crates
from pathlib import Path

legal = re.compile(r'^(copying|copyright|licen[cs]e|notice|patents?|authors)([._-].*|v[0-9]+)?$', re.I)
extra = {'jpeg': ['README.ijg'], 'freetype': ['docs/FTL.TXT', 'docs/GPLv2.TXT'],
         'bluray': ['contrib/libudfread/COPYING'], 'flac': ['COPYING.Xiph'],
         'ssh2': ['COPYING'], 'openssl': ['LICENSE.txt']}
headers = {'lua': 'src/lua.h', 'decklink': 'Linux/include/DeckLinkAPI.h',
           'nvcodec': 'include/ffnvcodec/nvEncodeAPI.h'}


def emit(label, data):
    if not data.strip() or b'\0' in data:
        raise SystemExit('Invalid notice ' + label)
    try:
        text = data.decode()
    except UnicodeDecodeError:
        text = data.decode('latin1')
    print('\n===== ' + label + ' =====\n')
    print(text.rstrip())


def collect(base, directory):
    source = base / directory
    paths = set(extra.get(directory, []))
    for root, dirs, files in os.walk(source):
        dirs[:] = [d for d in dirs if d not in ('vlc_build', 'autom4te.cache', '.git', 'tests', 'test', 'examples', 'build')]
        for name in files:
            path = Path(root, name)
            if (legal.fullmatch(name) or path.parent.name == 'LICENSES') and not name.endswith(('.in', '.cfg', '.orig', '.py', '.c', '.h', '.pm')):
                if path.stat().st_size and not path.is_symlink():
                    paths.add(str(path.relative_to(source)))
    if directory in headers:
        header = headers[directory]
        data = (source / header).read_bytes()
        emit(directory + '/' + header, data[data.index(b'* Copyright (C) 1994'):] if directory == 'lua'
             else data[:data.index(b'*/')+2])
    elif not paths:
        raise SystemExit('Missing licence for ' + directory)
    for name in sorted(paths):
        emit(directory + '/' + name, (source / name).read_bytes())


def rust():
    for name, archive in crates():
        with tarfile.open(archive) as tar:
            files = [m for m in tar if m.isfile() and legal.fullmatch(Path(m.name).name)]
            if not files:
                raise SystemExit('Missing Rust licence for ' + name)
            for member in files:
                emit(member.name, tar.extractfile(member).read())
    doc = Path(subprocess.check_output(['rustc', '+nightly', '--print', 'sysroot'], text=True).strip()) / 'share/doc/rust'
    text = (doc / 'COPYRIGHT-library.html').read_text()
    emit('Rust standard library', html.unescape(re.sub('<[^>]+>', '', text)).encode())
    for path in sorted((doc / 'licenses').glob('*.txt')):
        emit('Rust / ' + path.name, path.read_bytes())


def main(assets, abis):
    print("""VLCCraft for Android TV — third-party notices
The combined program is distributed under GNU GPL version 3 (COPYING.GPLv3).
This collection includes build tools and libraries whose code may be omitted by the linker.
This software is based in part on the work of the Independent JPEG Group.
VLCCraft modifications, December 2026: Android TV interface, VLC modules,
USB disc access, DVD navigation, libaacs drive patch and picture processing.
The build renames private OpenSSL libcrypto symbols and combines them with libssh2.
See the accompanying source for patches, build scripts and component terms.""")
    aacs = WORK / 'aacs' / abis[0] / 'src/src/libaacs/aacs.c'
    with aacs.open('rb') as source:
        header = source.read(4096)
        emit('libaacs / aacs.c', header[:header.index(b'*/') + 2])
    emit('libvlcjni / LICENSE', (WORK / 'libvlcjni/LICENSE').read_bytes())
    for path in sorted(assets.iterdir()):
        if path.name.endswith(('LICENSE', 'LICENSE.txt', 'NOTICE.txt', 'CREDITS.md')) and path.name != 'THIRD-PARTY-NOTICES.txt':
            emit(path.name, path.read_bytes())
    for path in ('NOTICE', 'NOTICE.toolchain', 'toolchains/llvm/prebuilt/linux-x86_64/NOTICE'):
        emit('Android NDK / ' + path, (NDK / path).read_bytes())
    bases = [contrib(abi) for abi in abis]
    for directory in sorted({d for _, d, _ in SOURCES}):
        base = next((b for b in bases if (b / directory).is_dir()), None)
        if base is None:
            raise SystemExit('Missing contrib directory ' + directory)
        collect(base, directory)
    if os.getenv('VLCCRAFT_OBJECTS') == '1':
        rust()


if __name__ == '__main__':
    main(Path(sys.argv[1]), sys.argv[2:])
