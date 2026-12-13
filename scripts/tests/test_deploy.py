"""Exercise deployment failure ordering without a registry, SSH server or running containers."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
REVISION = 'a' * 40


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='barb-relay-deploy-test-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        (self.root / 'scripts').mkdir()
        (self.root / 'infra').mkdir()
        (self.root / 'bin').mkdir()
        shutil.copyfile(ROOT / 'scripts/deploy.sh', self.root / 'scripts/deploy.sh')
        shutil.copyfile(ROOT / 'scripts/deployment_common.sh', self.root / 'scripts/deployment_common.sh')
        (self.root / 'infra/.env').write_text('DOMAIN_NAME=test.example.com\n')
        backup = self.root / 'scripts/backup.sh'
        backup.write_text('#!/bin/sh\nprintf "backup\\n" >> "$TEST_LOG"\nexit "${BACKUP_EXIT:-0}"\n')
        backup.chmod(0o755)
        docker = self.root / 'bin/docker'
        docker.write_text('''#!/usr/bin/env python3
import json,os,sys
args=sys.argv[1:]
with open(os.environ['TEST_LOG'],'a') as log:
    log.write(json.dumps(args)+'\\n')
if 'ps' in args: print('existing-postgres')
if os.environ.get('FAIL_ACTION') in args: sys.exit(1)
''')
        docker.chmod(0o755)
        git = self.root / 'bin/git'
        git.write_text('''#!/usr/bin/env python3
import os,sys
if 'rev-parse' in sys.argv: print(os.environ['TEST_REVISION'])
if 'status' in sys.argv and os.environ.get('DIRTY'): print(' M application.java')
''')
        git.chmod(0o755)
        self.env = {**os.environ, 'PATH': str(self.root / 'bin') + ':' + os.environ['PATH'],
                    'TEST_LOG': str(self.root / 'commands.log'), 'TEST_REVISION': REVISION,
                    'IMAGE_TAG': 'sha-' + REVISION,
                    'IMAGE_REPOSITORY_PREFIX': 'ghcr.io/example/barb-relay/'}
        for name in ('FAIL_ACTION', 'BACKUP_EXIT', 'DIRTY', 'BARB_RELAY_ENV_FILE'):
            self.env.pop(name, None)

    def run_deploy(self, *arguments, **overrides):
        return subprocess.run(['bash', str(self.root / 'scripts/deploy.sh'), *arguments],
                              env={**self.env, **overrides}, capture_output=True, text=True)

    def commands(self):
        path = self.root / 'commands.log'
        return [json.loads(line) if line.startswith('[') else line for line in path.read_text().splitlines()] if path.exists() else []

    def assert_not_started(self):
        self.assertFalse(any(isinstance(command, list) and 'up' in command for command in self.commands()))
        self.assertFalse((self.root / '.local/deployed-image-tag').exists())

    def test_pull_precedes_backup_and_restart(self):
        result = self.run_deploy('deploy', '--pull')
        self.assertEqual(result.returncode, 0, result.stderr)
        commands = self.commands()
        pull = next(index for index, command in enumerate(commands) if 'pull' in command)
        preflight = next(index for index, command in enumerate(commands) if 'run' in command)
        restart = next(index for index, command in enumerate(commands) if isinstance(command, list) and 'up' in command)
        self.assertLess(pull, preflight)
        self.assertLess(preflight, commands.index('backup'))
        self.assertLess(commands.index('backup'), restart)
        self.assertFalse(any('build' in command for command in commands))
        self.assertIn('--no-build', commands[restart])
        self.assertIn('--wait', commands[restart])
        self.assertEqual((self.root / '.local/deployed-image-tag').read_text().strip(), 'sha-' + REVISION)

    def test_workflow_release_tag_is_accepted_and_recorded(self):
        release = 'sha-' + REVISION + '-12345-2'
        result = self.run_deploy('deploy', '--pull', IMAGE_TAG=release)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.root / '.local/deployed-image-tag').read_text().strip(), release)

    def test_failed_pull_leaves_stack_untouched(self):
        result = self.run_deploy('deploy', '--pull', FAIL_ACTION='pull')
        self.assertNotEqual(result.returncode, 0)
        self.assert_not_started()
        self.assertNotIn('backup', self.commands())

    def test_failed_preflight_prevents_restart(self):
        self.assertNotEqual(self.run_deploy('deploy', '--pull', FAIL_ACTION='run').returncode, 0)
        self.assert_not_started()

    def test_failed_backup_prevents_restart(self):
        self.assertNotEqual(self.run_deploy('deploy', '--pull', BACKUP_EXIT='1').returncode, 0)
        self.assert_not_started()

    def test_failed_health_gate_does_not_record_success(self):
        self.assertNotEqual(self.run_deploy('deploy', '--pull', FAIL_ACTION='up').returncode, 0)
        self.assertFalse((self.root / '.local/deployed-image-tag').exists())

    def test_failed_release_preserves_last_successful_tag(self):
        state = self.root / '.local/deployed-image-tag'
        state.parent.mkdir()
        state.write_text('previous-release\n')
        self.assertNotEqual(self.run_deploy('deploy', '--pull', FAIL_ACTION='up').returncode, 0)
        self.assertEqual(state.read_text(), 'previous-release\n')

    def test_pull_requires_explicit_commit_tag_and_registry(self):
        for overrides in ({'IMAGE_TAG': 'local'}, {'IMAGE_REPOSITORY_PREFIX': ''}):
            with self.subTest(overrides=overrides):
                self.assertNotEqual(self.run_deploy('deploy', '--pull', **overrides).returncode, 0)
                self.assert_not_started()

    def test_revision_mismatch_prevents_pull(self):
        self.assertNotEqual(self.run_deploy('deploy', '--pull', IMAGE_TAG='sha-' + 'b' * 40).returncode, 0)
        self.assertFalse(any('pull' in command for command in self.commands()))
        self.assert_not_started()

    def test_dirty_checkout_prevents_pull(self):
        self.assertNotEqual(self.run_deploy('deploy', '--pull', DIRTY='1').returncode, 0)
        self.assertFalse(any('pull' in command for command in self.commands()))
        self.assert_not_started()

    def test_local_build_remains_available(self):
        self.assertEqual(self.run_deploy('deploy').returncode, 0)
        self.assertTrue(any('build' in command for command in self.commands()))

    def test_rollback_can_pull_missing_release_images(self):
        result = self.run_deploy('rollback', 'sha-' + 'b' * 40)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(any('pull' in command and 'missing' in command for command in self.commands()))
        self.assertFalse(any('build' in command for command in self.commands()))


if __name__ == '__main__':
    unittest.main()
