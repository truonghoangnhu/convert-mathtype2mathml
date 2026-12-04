#!/usr/bin/env python3
"""Assemble the scoped DSMT4 delivery from a clean, built checkout."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[2]

# Version -> (acceptance snapshot, delivery guide). A bundle names one snapshot and opens on
# one guide, so a recorded version cannot be packaged with a different pair.
RELEASES = {
    '2026.11.24': ('docs/acceptance/dsmt4-2026-11-24/', 'docs/dsmt4_delivery_guide.md'),
    '2026.12.03': ('docs/acceptance/dsmt4-2026-12-01/', 'docs/dsmt4_delivery_guide_2026-12-03.md'),
}
FIRST_RELEASE_DATE = (2026, 11, 24)


def select_release(version, snapshot, guide, packaged):
    """Return the (snapshot, guide) pair for a bundle; raise ValueError if it is not usable."""
    recorded = RELEASES.get(version)
    if recorded is None and not (snapshot and guide):
        raise ValueError(f'version {version} has no recorded snapshot and guide; '
                         'pass --snapshot and --guide')
    snapshot = (snapshot or recorded[0]).rstrip('/') + '/'
    guide = guide or recorded[1]
    if recorded and (snapshot, guide) != recorded:
        raise ValueError(f'version {version} is recorded with snapshot {recorded[0]} and guide '
                         f'{recorded[1]}; got snapshot {snapshot} and guide {guide}')
    if not snapshot.startswith('docs/acceptance/') or snapshot + 'SHA256SUMS' not in packaged:
        raise ValueError(f'snapshot {snapshot} is not an acceptance snapshot packaged from docs/')
    if not guide.endswith('.md') or guide not in packaged:
        raise ValueError(f'guide {guide} is not a Markdown file packaged from this checkout')
    return snapshot, guide


def entry_date(version):
    """Return the (year, month, day) stamped on every ZIP entry.

    A version that is a calendar date the ZIP format can store (1980-2107) is used as is;
    any other identifier keeps the date of the first release.
    """
    try:
        day = datetime.datetime.strptime(version, '%Y.%m.%d')
    except ValueError:
        return FIRST_RELEASE_DATE
    return (day.year, day.month, day.day) if 1980 <= day.year <= 2107 else FIRST_RELEASE_DATE


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', default='2026.11.24',
                        help='bundle version; recorded versions: ' + ', '.join(RELEASES))
    parser.add_argument('--snapshot', help='acceptance snapshot directory named in BUILD_INFO.json; '
                        'default: the one recorded for the version')
    parser.add_argument('--guide', help='delivery guide linked from START_HERE.md; '
                        'default: the one recorded for the version')
    parser.add_argument('--out-dir', type=Path, default=ROOT / 'out/releases')
    args = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]*', args.version):
        parser.error('version must be a filename-safe identifier')
    tracked = subprocess.check_output(['git', 'ls-files', '-z'], cwd=ROOT).decode().split('\0')
    paths = [p for p in tracked if p and (p.startswith(('docs/', 'scripts/transpect/',
             'fixtures/dsmt4/chemistry-arrows/', 'samples/')) or p in ('README.md', 'LICENSE_transpect_docx2hub.txt'))]
    try:
        snapshot, guide = select_release(args.version, args.snapshot, args.guide, set(paths))
    except ValueError as error:
        parser.error(str(error))
    if subprocess.check_output(['git', 'status', '--porcelain', '--untracked-files=no'], cwd=ROOT):
        parser.error('commit tracked working-tree changes before packaging')
    revision = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    jar = ROOT / 'target/docx-html-math-1.0.0-jar-with-dependencies.jar'
    if not jar.is_file():
        parser.error('missing built JAR; run mvn package first')
    name = 'dsmt4-migration-' + args.version
    out = args.out_dir.resolve()
    zip_path = out / (name + '.zip')
    jar_path = out / (name + '.jar')
    sums_path = out / (name + '-SHA256SUMS')
    if any(p.exists() for p in (zip_path, jar_path, sums_path)):
        parser.error('output exists; choose a new output directory')
    payload = {p: (ROOT / p).read_bytes() for p in paths}
    payload['lib/docx-html-math.jar'] = jar.read_bytes()
    payload['START_HERE.md'] = (
        '# DSMT4 migration delivery\n\n'
        f'Read [the delivery guide]({guide}) for checksum verification, '
        'examples, external-runtime installation and the scoped acceptance results.\n\n'
        'Run the guide commands from this extracted top-level folder.\n'
    ).encode()
    payload['BUILD_INFO.json'] = (json.dumps({
        'version': args.version, 'source_commit': revision,
        'jar_sha256': hashlib.sha256(payload['lib/docx-html-math.jar']).hexdigest(),
        'external_runtime_bundled': False,
        'acceptance_snapshot': snapshot, 'delivery_guide': guide,
    }, indent=2) + '\n').encode()
    payload['SHA256SUMS'] = ''.join(hashlib.sha256(data).hexdigest() + '  ' + path + '\n'
                                    for path, data in sorted(payload.items())).encode()
    stamp = entry_date(args.version) + (0, 0, 0)
    out.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(zip_path, 'x', compression=zipfile.ZIP_DEFLATED) as archive:
        for path, data in sorted(payload.items()):
            entry = zipfile.ZipInfo(name + '/' + path, date_time=stamp)
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.external_attr = (0o100755 if path.endswith('.sh') else 0o100644) << 16
            archive.writestr(entry, data)
    with jar_path.open('xb') as stream:
        stream.write(payload['lib/docx-html-math.jar'])
    with sums_path.open('x') as stream:
        for path in (zip_path, jar_path):
            stream.write(hashlib.sha256(path.read_bytes()).hexdigest() + '  ' + path.name + '\n')
    print(json.dumps({'zip': str(zip_path), 'jar': str(jar_path), 'checksums': str(sums_path),
                      'source_commit': revision, 'acceptance_snapshot': snapshot,
                      'delivery_guide': guide}, indent=2))


if __name__ == '__main__':
    main()
