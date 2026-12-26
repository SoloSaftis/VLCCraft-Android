#!/usr/bin/env -S python3 -B
# SPDX-License-Identifier: GPL-2.0-or-later
"""Build a release source archive from a clean checkout and local caches."""
import argparse
import json
import os
import re
import shutil
import subprocess
import tarfile
import tempfile
from pathlib import Path
from release_inputs import ANDROID, ROOT, WORK, SOURCES, public_checkout, contrib, crates, digest, version


def pin(script):
    return re.search(r'^pin=([0-9a-f]{40})', (ANDROID / script).read_text(), re.M)[1]


def git_source(repo, revision, dest):
    # Export only objects at the requested commit, never .git, local configs or outputs.
    dest.mkdir(parents=True)
    with tempfile.TemporaryFile(dir=WORK) as stream:
        subprocess.run(['git', '-C', WORK / repo, 'archive', revision], stdout=stream, check=True)
        stream.seek(0)
        with tarfile.open(fileobj=stream, mode='r|') as tar:
            for item in tar:
                if item.name == 'KEYDB.cfg':  # unused upstream sample
                    continue
                tar.extract(item, dest, filter='data')
    (dest / '.source-revision').write_text(revision + '\n')


def public_tree(dest):
    # Copy only tracked files from the public checkout made by publish-public.sh.
    paths = subprocess.check_output(['git', 'ls-files', '-z'], cwd=ROOT, text=True)
    for name in paths.split('\0')[:-1]:
        src = ROOT / name
        if not src.is_file() or src.is_symlink():
            raise SystemExit('Unexpected public entry ' + name)
        (dest / name).parent.mkdir(parents=True, exist_ok=True)
        if name == 'po/Makefile.in.in':
            # VLC bootstrap may have regenerated this host-specific file.
            with (dest / name).open('wb') as out:
                subprocess.run(['git', 'show', ':' + name], cwd=ROOT, stdout=out, check=True)
        else:
            shutil.copy(src, dest / name)
    omit_desktop_dialog(dest / 'modules/gui/qt')


def omit_desktop_dialog(qt):
    # Some public exports still carry the unrelated desktop download dialog.
    headers = list(qt.glob('util/keydb*.hpp'))
    if not headers:
        return
    filters = {
        'Makefile.am': r'/util\/keydb.*hpp/d',
        'meson.build': r'/util\/keydb.*hpp/d',
        'dialogs/dialogs_provider.cpp': r'/util\/keydb.*hpp/d; /^void DialogsProvider::discKeysDialog(/,/^}$/d',
        'dialogs/dialogs_provider.hpp': '/void discKeysDialog(/d',
        'dialogs/dialogs/qml/Dialogs.qml': '/notificationTitle === "Blu-ray AACS/,/^        }$/d',
        'player/qml/redesign/RedesignPlayer.qml': '/"disc-keys"/d',
    }
    for name, rule in filters.items():
        path = qt / name
        result = subprocess.check_output(['sed', rule, path])
        if not result or result == path.read_bytes() or b'discKeysDialog' in result:
            raise SystemExit('Review desktop dialog exclusions in ' + name)
        path.write_bytes(result)
    if len(headers) != 1:
        raise SystemExit('Review desktop headers')
    headers[0].unlink()


def checked_copy(src, dest, sums, alias=None):
    pairs = [line.split() for line in sums.read_text().splitlines()]
    if [digest(src, 'sha512'), alias or src.name] not in pairs:
        raise SystemExit('Unverified input ' + src.name)
    shutil.copyfile(src, dest / src.name)


def downloads(dest, cache, tools):
    target = dest / 'contrib/tarballs'
    target.mkdir(exist_ok=True)
    for pkg, _, name in SOURCES:
        src = cache / name
        commit = re.search(r'-([0-9a-f]{40})\.tar\.xz$', name)
        if commit:
            rev = commit[1]
            with tarfile.open(src) as tar:
                if tar.pax_headers.get('comment') != rev or rev not in (ROOT / 'contrib/src' / pkg / 'rules.mak').read_text():
                    raise SystemExit('Wrong git archive ' + name)
            shutil.copyfile(src, target / name)
            # Upstream .githash contains the builder's absolute directory.
            (target / name.replace('.tar.xz', '.githash')).write_text(f'{rev} ./{name}\n')
        else:
            alias = None
            if pkg == 'protoc':
                pkg = 'protobuf'
                alias = next(n for p, _, n in SOURCES if p == pkg)
            checked_copy(src, target, ROOT / 'contrib/src' / pkg / 'SHA512SUMS', alias)
    for src in tools.glob('*.tar.*'):
        checked_copy(src, dest / 'extras/tools', ROOT / 'extras/tools/SHA512SUMS')


def dependencies(dest):
    work = dest / 'android/.work'
    for repo, script, name in [('libvlcjni', 'build-engine.sh', 'libvlcjni'),
                               ('libaacs.git', 'build-aacs.sh', 'libaacs-source'),
                               ('oadec', 'build-objects.sh', 'oadec')]:
        git_source(repo, pin(script), work / name)
    dvd = 'vlc-' + pin('stage-dvd.sh')
    (work / dvd).mkdir()
    for checksum, name in re.findall(r'^([a-f0-9]{64})  (\S+)$', (ANDROID / 'stage-dvd.sh').read_text(), re.M):
        if digest(WORK / dvd / name) != checksum:
            raise SystemExit('DVD source mismatch ' + name)
        shutil.copyfile(WORK / dvd / name, work / dvd / name)
    (work / 'crates').mkdir()
    for name, archive in crates():
        shutil.copyfile(archive, work / 'crates' / archive.name)
        with tarfile.open(archive) as tar:
            tar.extractall(work / 'vendor', filter='data')
        package = work / 'vendor' / name
        files = {str(p.relative_to(package)): digest(p) for p in package.rglob('*') if p.is_file()}
        (package / '.cargo-checksum.json').write_text(json.dumps({'files': files, 'package': digest(archive)}))
    config = dest / 'android/.cargo'
    config.mkdir()
    (config / 'config.toml').write_text('[source.crates-io]\nreplace-with = "bundled"\n[source.bundled]\ndirectory = ".work/vendor"\n')


def inventory(dest):
    private = re.compile(rb'-----BEGIN [A-Z ]*PRIVATE KEY-----\s*\r?\n|@pm[.]me|github_pat_[A-Za-z0-9_]{30,}')
    home = re.compile(rb'/(?:home|Users)/[\w.-]+/')
    with (dest / 'SOURCE-SHA256SUMS').open('w') as out:
        for path in sorted(dest.rglob('*')):
            name = str(path.relative_to(dest))
            if path.is_symlink() or path.name.lower() == 'keydb.cfg' or path.suffix.lower() in ('.jks', '.p12', '.keystore', '.apk', '.key', '.pfx'):
                raise SystemExit('Unexpected entry ' + name)
            if not path.is_file() or name == 'SOURCE-SHA256SUMS':
                continue
            # Check across block boundaries. Never load a dependency archive.
            carry = b''
            normalize = False
            with path.open('rb') as stream:
                while chunk := stream.read(1024 * 1024):
                    data = carry + chunk
                    if private.search(data) or os.fsencode(Path.home()) + b'/' in data:
                        raise SystemExit('Private content in ' + name)
                    normalize |= bool(home.search(data))
                    carry = data[-4096:]
            if normalize:
                if not name.startswith(('contrib/src/vpl/', 'doc/libvlc/downloader.c', 'extras/misc/stackhandler.py',
                                        'extras/ci/gitlab-ci.yml', 'modules/gui/macosx/Resources/Button-Icons/',
                                        'android/.work/oadec/tools/measure/test_measure.py')):
                    raise SystemExit('Review path in ' + name)
                path.write_bytes(home.sub(lambda m: b'/src/'.ljust(len(m[0]), b'/'), path.read_bytes()))
            print(digest(path), ' ' + name, file=out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--rehearsal', action='store_true', help='allow a staged public tree and shared contrib caches')
    args = parser.parse_args()
    public_checkout(after_build=True, rehearsal=args.rehearsal)
    if WORK.is_symlink() or WORK not in (args.output.resolve(), *args.output.resolve().parents):
        raise SystemExit('Use an output directory under android/.work')
    args.output.mkdir(parents=True, exist_ok=True)
    if os.getenv('VLCCRAFT_OBJECTS') not in ('0', '1'):
        raise SystemExit('Set VLCCRAFT_OBJECTS=0 or 1')
    for abi in ('arm64-v8a', 'armeabi-v7a'):
        contrib(abi)
    cache = (ROOT / 'contrib').resolve()
    if args.rehearsal:
        cache = contrib('arm64-v8a').resolve().parent
    name = 'VLCCraft-Android-TV-' + version()[0] + ('-rehearsal' if args.rehearsal else '') + '-source'
    with tempfile.TemporaryDirectory(dir=args.output.resolve()) as tmp:
        dest = Path(tmp) / name
        public_tree(dest)
        dependencies(dest)
        downloads(dest, cache / 'tarballs', cache.parent / 'extras/tools')
        rev = 'unreleased rehearsal' if args.rehearsal else subprocess.check_output(
            ['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        objects = os.environ['VLCCRAFT_OBJECTS']
        (dest / 'BUILD.txt').write_text(f"""{name}
Base revision {rev}
See android/README.md for host tools, SDK 35, NDK r28c and JDK 21.
Check the unmodified files before building from this directory on Linux:
sha256sum -c SOURCE-SHA256SUMS
JOBS=5 VLCCRAFT_OBJECTS={objects} android/build-tv.sh both

Use an external writable XDG_RUNTIME_DIR for a new development signature.
The build reads bundled source snapshots under android/.work, contrib/tarballs
and android/.work/vendor. Host tool requirements depend on the host system.
All application patches are in the tree. The upstream sample key file and unrelated desktop download dialog are omitted.
Example home paths in upstream documentation and tests are normalized.
""")
        inventory(dest)
        archive = Path(tmp) / (name + '.tar.xz')
        with archive.open('xb') as out, subprocess.Popen(
                ['tar', '--sort=name', '--owner=0', '--group=0', '--numeric-owner',
                 '--mtime=@0', '-cf', '-', name], cwd=tmp, stdout=subprocess.PIPE) as tar:
            with tar.stdout:
                subprocess.run(['xz', '-6', '-T1'], stdin=tar.stdout, stdout=out, check=True)
            if tar.wait():
                raise SystemExit('Source tar failed')
        subprocess.run(['xz', '-t', archive], check=True)
        archive.replace(args.output / archive.name)


if __name__ == '__main__':
    main()
