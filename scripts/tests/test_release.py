"""Source-free release, stale deployment and state-preservation regression checks."""
import fcntl
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('release', ROOT / 'scripts/release.py')
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)
REVISION = 'a' * 40
PREFIX = 'ghcr.io/example/barb-relay/'
IMAGES = {component: PREFIX + 'barb-relay-' + component + '@sha256:' + 'b' * 64
          for component in ('core', 'delivery', 'ui')}


def minimal_model():
    services = {name: {'image': IMAGES.get(name, 'redis:7-alpine')} for name in release.SERVICES}
    services['nginx']['image'] = IMAGES['ui']
    for name in ('core', 'delivery'):
        services[name]['environment'] = dict(OTEL_JAVAAGENT_ENABLED='false', OTEL_TRACES_EXPORTER='none',
                                            OTEL_METRICS_EXPORTER='none', OTEL_LOGS_EXPORTER='none',
                                            WEBHOOK_ALLOW_LOOPBACK='false')
    return {'services': services}


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='barb-release-test-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.home = self.root / 'host'
        (self.home / 'infra/secrets').mkdir(parents=True)
        (self.home / 'infra/.env').write_text('DOMAIN_NAME=test.example.com\n')
        (self.home / 'infra/secrets/signing.key').write_text('host-secret-must-survive')
        self.output = self.root / 'output'
        self.images_file = self.root / 'images.json'
        inspected = [{'RepoTags': ['barb-relay-' + name + ':ci'], 'RepoDigests': [reference],
                      'Config': {'Labels': {'org.opencontainers.image.revision': REVISION}}}
                     for name, reference in IMAGES.items()]
        self.images_file.write_text(json.dumps(inspected))

    def package(self, run=10, attempt=1):
        tag = 'sha-' + REVISION + '-123-' + str(attempt)
        with patch.dict(os.environ, GITHUB_REPOSITORY='example/barb-relay'):
            with patch.object(release.subprocess, 'check_output', return_value=REVISION + '\n'):
                with patch.object(release.subprocess, 'run'):
                    with patch.object(release, 'runtime_config', return_value=minimal_model()):
                        release.build(ROOT, self.output, REVISION, tag, run, self.images_file)
        archive = self.output / 'barb-relay-deployment.tar.gz'
        release.install(archive, release.digest(archive), self.home)
        return self.home / 'releases' / tag

    def test_bundle_has_only_runtime_files_and_never_overwrites_host_secrets(self):
        directory = self.package()
        self.assertEqual(set(release.manifest(directory)['files']), set(release.FILES))
        self.assertEqual((self.home / 'infra/secrets/signing.key').read_text(), 'host-secret-must-survive')
        self.assertEqual((self.home / 'infra/.env').read_text(), 'DOMAIN_NAME=test.example.com\n')
        self.assertFalse((directory / '.git').exists())
        self.assertFalse(any('Dockerfile' in name or name.startswith('barb-relay-core/') for name in release.FILES))
        archive = self.output / 'barb-relay-deployment.tar.gz'
        release.install(archive, release.digest(archive), self.home)

    def test_initialization_preserves_existing_environment_and_credentials(self):
        directory = self.package()
        expected_environment = (self.home / 'infra/.env').read_bytes()
        first = self.deploy(directory, 'init')
        self.assertEqual(first.returncode, 0, first.stderr)
        keys = {path.name: path.read_bytes() for path in (self.home / 'infra/secrets').iterdir()}
        second = self.deploy(directory, 'init')
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual((self.home / 'infra/.env').read_bytes(), expected_environment)
        self.assertEqual(keys, {path.name: path.read_bytes() for path in (self.home / 'infra/secrets').iterdir()})
        self.assertEqual(keys['signing.key'], b'host-secret-must-survive')
        self.assertNotIn('grafana-admin.key', keys)

    def test_wrong_checksum_is_rejected_before_installation(self):
        archive = self.root / 'invalid.tar.gz'
        archive.write_bytes(b'invalid')
        with self.assertRaises(ValueError):
            release.install(archive, '0' * 64, self.home)
        self.assertFalse((self.home / 'releases').exists())

    def test_path_traversal_and_symbolic_links_are_rejected(self):
        for name, kind in (('../infra/.env', tarfile.REGTYPE), ('scripts/release.py', tarfile.SYMTYPE)):
            archive = self.root / 'unsafe.tar.gz'
            with tarfile.open(archive, 'w:gz') as bundle:
                entry = tarfile.TarInfo(name)
                entry.type = kind
                entry.linkname = '/etc/passwd' if kind == tarfile.SYMTYPE else ''
                bundle.addfile(entry, io.BytesIO())
            with self.assertRaises(ValueError):
                release.install(archive, release.digest(archive), self.home)

    def test_tampering_and_extra_files_are_rejected(self):
        directory = self.package()
        (directory / 'scripts/deploy.sh').write_text('modified')
        with self.assertRaises(ValueError):
            release.manifest(directory)

    def test_config_and_verified_image_revision_must_match(self):
        inspected = json.loads(self.images_file.read_text())
        inspected[0]['Config']['Labels']['org.opencontainers.image.revision'] = 'c' * 40
        self.images_file.write_text(json.dumps(inspected))
        with self.assertRaises(ValueError):
            self.package()

    def test_old_workflow_and_old_attempt_are_rejected_after_a_newer_attempt(self):
        directory = self.package(run=10)
        release.guard(self.home, directory)
        newer = self.package(run=11, attempt=2)
        release.guard(self.home, newer)
        with self.assertRaises(ValueError):
            release.guard(self.home, directory)
        release.guard(self.home, newer)
        self.assertEqual(json.loads((self.home / '.local/latest-deployment.json').read_text())['run_number'], 11)

    def test_failed_candidate_does_not_change_current_and_rollback_keeps_high_water_mark(self):
        first = self.package(run=10)
        release.guard(self.home, first)
        release.activate(self.home, first)
        second = self.package(run=11, attempt=2)
        release.guard(self.home, second)
        self.assertEqual((self.home / 'current').resolve(), first)
        release.activate(self.home, second)
        self.assertEqual((self.home / 'previous').resolve(), first)
        release.activate(self.home, first)
        self.assertEqual((self.home / 'current').resolve(), first)
        self.assertEqual(json.loads((self.home / '.local/latest-deployment.json').read_text())['run_number'], 11)

    def docker(self):
        binary = self.root / 'bin'
        binary.mkdir(exist_ok=True)
        docker = binary / 'docker'
        docker.write_text('''#!/usr/bin/env python3
import json,os,sys
with open(os.environ['TEST_LOG'],'a') as log: log.write(json.dumps(sys.argv[1:])+'\\n')
if 'ps' in sys.argv: print('postgres-container' if os.environ.get('RUNNING_DB') else '')
if 'exec' in sys.argv and 'pg_dump' in ' '.join(sys.argv): print('PGDMP-fixture')
if os.environ.get('FAIL_ACTION') in sys.argv: sys.exit(1)
''')
        docker.chmod(0o755)
        git = binary / 'git'
        git.write_text('#!/bin/sh\necho "Git must not be invoked on the VPS" >&2\nexit 99\n')
        git.chmod(0o755)
        return {**os.environ, 'PATH': str(binary) + ':' + os.environ['PATH'],
                'TEST_LOG': str(self.root / 'commands.log'), 'BARB_RELAY_HOME': str(self.home)}

    def deploy(self, directory, *arguments, **overrides):
        environment = self.docker()
        environment.update(overrides)
        return subprocess.run(['bash', str(directory / 'scripts/deploy.sh'), *arguments],
                              env=environment, text=True, capture_output=True)

    def test_artifact_deployment_needs_no_git_and_records_only_healthy_release(self):
        directory = self.package()
        result = self.deploy(directory, 'deploy', '--pull')
        self.assertEqual(result.returncode, 0, result.stderr)
        commands = (self.root / 'commands.log').read_text()
        self.assertNotIn('"build"', commands)
        self.assertIn('"--no-build"', commands)
        self.assertIn('"--project-name", "barb-relay"', commands)
        self.assertEqual((self.home / 'current').resolve(), directory)
        self.assertEqual((self.home / 'infra/secrets/signing.key').read_text(), 'host-secret-must-survive')

    def test_failed_health_keeps_previous_release_and_high_water_mark(self):
        first = self.package()
        release.activate(self.home, first)
        second = self.package(run=11, attempt=2)
        result = self.deploy(second, 'deploy', '--pull', FAIL_ACTION='up')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual((self.home / 'current').resolve(), first)
        self.assertEqual(json.loads((self.home / '.local/latest-deployment.json').read_text())['run_number'], 11)

    def test_host_lock_blocks_deployment_before_docker_operations(self):
        directory = self.package()
        (self.home / '.local').mkdir()
        with (self.home / '.local/deploy.lock').open('w') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            result = self.deploy(directory, 'deploy', '--pull')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Another deployment', result.stderr)
        commands = (self.root / 'commands.log').read_text()
        self.assertNotIn('"pull"', commands)
        self.assertNotIn('"up"', commands)

    def test_backup_reuses_deployment_lock_and_writes_to_stable_host_directory(self):
        directory = self.package()
        result = self.deploy(directory, 'deploy', '--pull', RUNNING_DB='true')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(list((self.home / 'backups').glob('*.dump'))), 1)
        self.assertFalse((directory / 'backups').exists())

    def test_stale_release_is_rejected_before_pulling(self):
        first = self.package(run=10)
        second = self.package(run=11, attempt=2)
        release.guard(self.home, second)
        result = self.deploy(first, 'deploy', '--pull')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('stale deployment', result.stderr)
        self.assertNotIn('"pull"', (self.root / 'commands.log').read_text())

    def test_rollback_uses_retained_config_and_digests_without_git(self):
        first = self.package(run=10)
        release.activate(self.home, first)
        second = self.package(run=11, attempt=2)
        release.guard(self.home, second)
        release.activate(self.home, second)
        result = self.deploy(second, 'rollback', first.name)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.home / 'current').resolve(), first)
        self.assertEqual(json.loads((self.home / '.local/latest-deployment.json').read_text())['run_number'], 11)


@unittest.skipUnless(shutil.which('docker'), 'Docker Compose CLI required')
class ComposeBundleTest(unittest.TestCase):
    def test_real_model_is_source_free_otel_off_and_preserves_paths_volumes_and_healthchecks(self):
        config = release.runtime_config(ROOT, IMAGES)
        self.assertEqual(set(config['services']), release.SERVICES)
        with tempfile.TemporaryDirectory(prefix='barb-compose-model-') as temporary:
            home = Path(temporary)
            (home / 'infra').mkdir()
            model = home / 'runtime.json'
            model.write_text(json.dumps(config))
            environment = home / 'environment'
            environment.write_text('DOMAIN_NAME=test.example.com\nPOSTGRES_PASSWORD=test-only\n'
                                   'RABBITMQ_USERNAME=test\nRABBITMQ_PASSWORD=test-only\nREDIS_PASSWORD=test-only\n'
                                   'OTEL_JAVAAGENT_ENABLED=true\nOTEL_TRACES_EXPORTER=otlp\n')
            raw = subprocess.check_output(['docker', 'compose', '--project-name', 'barb-relay',
                    '--project-directory', str(home / 'infra'), '--env-file', str(environment),
                    '-f', str(model), 'config', '--format', 'json'],
                    env={**os.environ, 'BARB_RELAY_RELEASE_DIR': str(home / 'release')})
            resolved = json.loads(raw)
            self.assertEqual(resolved['services']['core']['environment']['OTEL_JAVAAGENT_ENABLED'], 'false')
            self.assertEqual(resolved['services']['core']['environment']['OTEL_TRACES_EXPORTER'], 'none')
            self.assertEqual(resolved['volumes']['postgres_data']['name'], 'barb-relay_postgres_data')
            self.assertEqual(resolved['secrets']['signing_key']['file'], str(home / 'infra/secrets/signing.key'))
            self.assertEqual(resolved['services']['nginx']['volumes'][0]['type'], 'bind')
            for service in resolved['services'].values():
                self.assertNotIn('build', service)
                self.assertIn('healthcheck', service)
            self.assertIn('$$REDIS_PASSWORD', config['services']['redis']['command'][-1])


if __name__ == '__main__':
    unittest.main()
