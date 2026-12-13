"""Guard secret-scan scope and publication severity policy without downloading databases."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location('security_scan', Path(__file__).resolve().parents[1] / 'security_scan.py')
SCAN = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SCAN)


class SecurityGateTest(unittest.TestCase):
    def test_high_and_critical_findings_block_even_without_a_fix(self):
        for severity in ('HIGH', 'CRITICAL'):
            with self.subTest(severity=severity), tempfile.TemporaryDirectory() as directory:
                report = Path(directory) / 'findings.json'
                report.write_text(json.dumps({'Results': [{'Vulnerabilities': [
                    {'Severity': severity, 'VulnerabilityID': 'CVE-example', 'PkgName': 'example', 'InstalledVersion': '1'}]}]}))
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertTrue(SCAN.summarize(report))

    def test_lower_severity_remains_visible_without_blocking(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / 'findings.json'
            report.write_text(json.dumps({'Results': [{'Vulnerabilities': [
                {'Severity': 'MEDIUM', 'VulnerabilityID': 'CVE-example', 'PkgName': 'example'}]}]}))
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                self.assertFalse(SCAN.summarize(report))
            self.assertIn('MEDIUM', output.getvalue())

    def test_snapshot_scans_tracked_ignored_files_but_not_private_untracked_files(self):
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryDirectory() as output:
            root = Path(directory)
            subprocess.run(['git', 'init', '-q', str(root)], check=True)
            (root / '.gitignore').write_text('*.key\n.local/\n')
            (root / 'tracked.key').write_text('tracked fixture')
            (root / 'private.key').write_text('private fixture')
            (root / 'application.java').write_text('publishable source')
            (root / 'outside-link').symlink_to('/etc/passwd')
            subprocess.run(['git', '-C', str(root), 'add', '-f', 'tracked.key'], check=True)
            with patch.object(SCAN, 'ROOT', root):
                SCAN.snapshot(Path(output))
            self.assertTrue((Path(output) / 'tracked.key').exists())
            self.assertTrue((Path(output) / 'application.java').exists())
            self.assertFalse((Path(output) / 'private.key').exists())
            self.assertFalse((Path(output) / 'outside-link').exists())

    def test_snapshot_does_not_follow_a_replaced_tracked_directory(self):
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryDirectory() as outside, tempfile.TemporaryDirectory() as output:
            root = Path(directory)
            subprocess.run(['git', 'init', '-q', str(root)], check=True)
            source = root / 'source'
            source.mkdir()
            (source / 'application.java').write_text('tracked content')
            subprocess.run(['git', '-C', str(root), 'add', 'source/application.java'], check=True)
            (source / 'application.java').unlink()
            source.rmdir()
            (Path(outside) / 'application.java').write_text('private content')
            source.symlink_to(outside, target_is_directory=True)
            with patch.object(SCAN, 'ROOT', root):
                SCAN.snapshot(Path(output))
            self.assertFalse((Path(output) / 'source/application.java').exists())

    def test_index_snapshot_reads_staged_content_after_worktree_changes(self):
        with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryDirectory() as output:
            root = Path(directory)
            subprocess.run(['git', 'init', '-q', str(root)], check=True)
            source = root / 'application.java'
            source.write_text('staged content')
            subprocess.run(['git', '-C', str(root), 'add', 'application.java'], check=True)
            source.write_text('unstaged content')
            with patch.object(SCAN, 'ROOT', root):
                SCAN.index_snapshot(Path(output))
            self.assertEqual((Path(output) / 'application.java').read_text(), 'staged content')

    def test_missing_required_language_coverage_fails_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            reports = Path(directory)
            with patch.object(SCAN, 'REPORTS', reports), patch.object(SCAN, 'run',
                    side_effect=lambda *_args, **_kwargs: (reports / 'java.json').write_text('{"Results": []}')):
                with self.assertRaisesRegex(RuntimeError, 'coverage missing'):
                    SCAN.scan(['rootfs', directory], 'java', 'jar')


if __name__ == '__main__':
    unittest.main()
