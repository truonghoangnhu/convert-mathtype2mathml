"""The delivery bundle must name the snapshot and guide that belong to its version."""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
CLI = ROOT / 'scripts/release/build_dsmt4_bundle.py'
SPEC = importlib.util.spec_from_file_location('build_dsmt4_bundle', CLI)
builder = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(builder)

OLD = ('docs/acceptance/dsmt4-2026-11-24/', 'docs/dsmt4_delivery_guide.md')
NEW = ('docs/acceptance/dsmt4-2026-12-01/', 'docs/dsmt4_delivery_guide_2026-12-03.md')
PACKAGED = {OLD[0] + 'SHA256SUMS', OLD[1], NEW[0] + 'SHA256SUMS', NEW[1],
            'docs/acceptance/dsmt4-2026-11-30/SHA256SUMS', 'docs/support_scope_policy.md'}


class ReleaseSelectionTest(unittest.TestCase):
    def test_default_version_keeps_the_historical_snapshot_and_guide(self):
        self.assertEqual(builder.RELEASES['2026.11.24'], OLD)
        self.assertEqual(builder.select_release('2026.11.24', None, None, PACKAGED), OLD)

    def test_255_release_selects_the_2026_12_01_snapshot_and_its_guide(self):
        self.assertEqual(builder.select_release('2026.12.03', None, None, PACKAGED), NEW)
        self.assertEqual(builder.select_release('2026.12.03', NEW[0].rstrip('/'), NEW[1], PACKAGED), NEW)
        summary = json.loads((ROOT / NEW[0] / 'ledger-summary.json').read_text())
        self.assertEqual(summary['result']['accepted'], 255)
        self.assertEqual(summary['total'], 265)

    def test_recorded_version_rejects_another_snapshot_or_guide(self):
        for snapshot, guide in ((OLD[0], None), (None, OLD[1]),
                                ('docs/acceptance/dsmt4-2026-11-30/', NEW[1])):
            with self.assertRaisesRegex(ValueError, 'is recorded with snapshot'):
                builder.select_release('2026.12.03', snapshot, guide, PACKAGED)
        with self.assertRaisesRegex(ValueError, 'is recorded with snapshot'):
            builder.select_release('2026.11.24', NEW[0], None, PACKAGED)

    def test_unrecorded_version_needs_an_explicit_packaged_pair(self):
        with self.assertRaisesRegex(ValueError, 'pass --snapshot and --guide'):
            builder.select_release('2027.01.01', None, None, PACKAGED)
        with self.assertRaisesRegex(ValueError, 'pass --snapshot and --guide'):
            builder.select_release('2027.01.01', NEW[0], None, PACKAGED)
        self.assertEqual(builder.select_release('2027.01.01', NEW[0], NEW[1], PACKAGED), NEW)
        with self.assertRaisesRegex(ValueError, 'not an acceptance snapshot'):
            builder.select_release('2027.01.01', 'docs/acceptance/dsmt4-2099-01-01/', NEW[1], PACKAGED)
        with self.assertRaisesRegex(ValueError, 'not an acceptance snapshot'):
            builder.select_release('2027.01.01', 'docs/', NEW[1], PACKAGED)
        with self.assertRaisesRegex(ValueError, 'not a Markdown file packaged'):
            builder.select_release('2027.01.01', NEW[0], 'docs/missing_guide.md', PACKAGED)

    def test_recorded_pairs_exist_in_this_checkout(self):
        for snapshot, guide in builder.RELEASES.values():
            self.assertTrue((ROOT / snapshot / 'SHA256SUMS').is_file(), snapshot)
            self.assertTrue((ROOT / guide).is_file(), guide)
        self.assertIn('acceptance/dsmt4-2026-12-01/', (ROOT / NEW[1]).read_text())

    def test_command_rejects_a_wrong_pair_before_writing(self):
        with tempfile.TemporaryDirectory() as out:
            done = subprocess.run(
                [sys.executable, str(CLI), '--version', '2026.12.03', '--snapshot', OLD[0],
                 '--out-dir', out], capture_output=True, text=True)
            self.assertEqual(done.returncode, 2)
            self.assertIn('is recorded with snapshot docs/acceptance/dsmt4-2026-12-01/', done.stderr)
            self.assertEqual(list(Path(out).iterdir()), [])


if __name__ == '__main__':
    unittest.main()
