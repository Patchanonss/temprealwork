#!/usr/bin/env python3
"""Check proposed review patches against their immutable Phase 5 baseline."""
from pathlib import Path
import subprocess
import tarfile
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BASELINE = '8271cf6'


def main():
    patches = sorted((ROOT / 'docs/engineering/reviews').glob('REV-*.patch'))
    if not patches:
        raise SystemExit('No proposed review patches found')
    with tempfile.TemporaryDirectory(prefix='meridian-review-') as directory:
        checkout = Path(directory)
        archive = checkout / 'baseline.tar'
        with archive.open('wb') as output:
            subprocess.run(['git', 'archive', BASELINE, 'services'], cwd=ROOT, stdout=output, check=True)
        with tarfile.open(archive) as source:
            source.extractall(checkout, filter='data')
        for patch in patches:
            subprocess.run(['git', 'apply', '--check', str(patch)], cwd=checkout, check=True)
            print(f'{patch.stem} applies to {BASELINE}')


if __name__ == '__main__':
    main()
