#!/usr/bin/env python3
"""Unit tests for OPS-702 local backup and restore rehearsal CLI."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/restore_rehearsal.py"
sys.path.insert(0, str(ROOT / "scripts"))
import restore_rehearsal  # noqa: E402


class RestoreRehearsalTest(unittest.TestCase):
    def _make_source(self, base: Path) -> Path:
        source = base / "source"
        (source / "postgres").mkdir(parents=True)
        (source / "postgres" / "PG_VERSION").write_text("16\n", encoding="utf-8")
        (source / "postgres" / "postgresql.conf").write_text("# sample\n", encoding="utf-8")
        (source / "provider-state.json").write_text(json.dumps({"operations": {"cmd-1": {"outcome": "SUCCEEDED"}}}), encoding="utf-8")
        return source

    def test_dry_run_copies_coordinated_state_and_preserves_source(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            source = self._make_source(base)
            backup = base / "backup"
            restore = base / "restore"

            before_sha = restore_rehearsal.sha256_file(source / "provider-state.json")
            proc = subprocess.run(
                [sys.executable, str(SCRIPT), "--source-state", str(source),
                 "--backup-dir", str(backup), "--restore-state", str(restore), "--dry-run"],
                capture_output=True, text=True, check=True,
            )
            summary = json.loads(proc.stdout)
            self.assertEqual(summary["status"], "DRY_RUN_VERIFIED")
            self.assertEqual(summary["providerStateSha256"], before_sha)
            self.assertTrue((backup / "backup-manifest.json").is_file())
            self.assertEqual(restore_rehearsal.sha256_file(restore / "provider-state.json"), before_sha)
            self.assertEqual(restore_rehearsal.sha256_file(source / "provider-state.json"), before_sha)
            self.assertEqual((restore / "postgres" / "PG_VERSION").read_text(encoding="utf-8").strip(), "16")

    def test_rejects_running_postgres_postmaster_pid(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            source = self._make_source(base)
            (source / "postgres" / "postmaster.pid").write_text("12345\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "postmaster.pid"):
                restore_rehearsal.perform_backup_and_restore(source, base / "backup", base / "restore")

    def test_rejects_missing_provider_snapshot(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            source = self._make_source(base)
            (source / "provider-state.json").unlink()
            with self.assertRaisesRegex(ValueError, "provider snapshot"):
                restore_rehearsal.perform_backup_and_restore(source, base / "backup", base / "restore")

    def test_rejects_overlapping_source_and_target(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            source = self._make_source(base)
            with self.assertRaisesRegex(ValueError, "disjoint"):
                restore_rehearsal.perform_backup_and_restore(source, source / "nested-backup", base / "restore")


if __name__ == "__main__":
    unittest.main()
