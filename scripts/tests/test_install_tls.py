"""Validate renewal-hook refusal paths without touching a deployment or invoking Docker."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class CertificateInstallTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='barb-relay-tls-test-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        for folder in ('scripts', 'infra', 'bin', 'renewed'):
            (self.root / folder).mkdir()
        shutil.copyfile(ROOT / 'scripts/install_tls.sh', self.root / 'scripts/install_tls.sh')
        shutil.copyfile(ROOT / 'scripts/deployment_common.sh', self.root / 'scripts/deployment_common.sh')
        (self.root / 'infra/.env').touch()
        (self.root / 'scripts/deploy.sh').write_text('#!/bin/sh\nprintf "%s" "$1" > "$TEST_DEPLOY_MARKER"\n')
        self.certificate = self.root / 'installed.crt'
        self.key = self.root / 'installed.key'
        self.certificate.write_text('previous certificate')
        self.key.write_text('previous key')
        config = {'services': {'nginx': {'environment': {'DOMAIN_NAME': 'demo.example.com'}}},
                  'secrets': {'nginx_certificate': {'file': str(self.certificate)},
                              'nginx_private_key': {'file': str(self.key)}}}
        (self.root / 'compose.json').write_text(json.dumps(config))
        docker = self.root / 'bin/docker'
        docker.write_text('#!/bin/sh\ncat "$TEST_COMPOSE_CONFIG"\n')
        docker.chmod(0o755)
        self.env = {**os.environ, 'PATH': str(self.root / 'bin') + ':' + os.environ['PATH'],
                    'BARB_RELAY_ENV_FILE': str(self.root / 'infra/.env'),
                    'TEST_COMPOSE_CONFIG': str(self.root / 'compose.json'),
                    'TEST_DEPLOY_MARKER': str(self.root / 'deployed')}
        self.env.pop('BARB_RELAY_COMPOSE_OVERRIDE', None)
        self.lineage = self.root / 'renewed'

    def certificate_for(self, hostname):
        subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '3',
                        '-subj', '/CN=' + hostname, '-addext', 'subjectAltName=DNS:' + hostname,
                        '-out', str(self.lineage / 'fullchain.pem'),
                        '-keyout', str(self.lineage / 'privkey.pem')],
                       check=True, capture_output=True, timeout=20)

    def install(self):
        return subprocess.run(['bash', str(self.root / 'scripts/install_tls.sh'), str(self.lineage)],
                              env=self.env, text=True, capture_output=True, timeout=20)

    def test_skips_unrelated_certificate_without_changing_files(self):
        self.certificate_for('another.example.com')
        self.assertEqual(self.install().returncode, 0)
        self.assertEqual(self.certificate.read_text(), 'previous certificate')
        self.assertFalse((self.root / 'deployed').exists())

    def test_mismatched_key_is_rejected_before_install(self):
        self.certificate_for('demo.example.com')
        subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:2048',
                        '-out', str(self.lineage / 'privkey.pem')], check=True, capture_output=True, timeout=20)
        self.assertNotEqual(self.install().returncode, 0)
        self.assertEqual(self.certificate.read_text(), 'previous certificate')
        self.assertEqual(self.key.read_text(), 'previous key')
        self.assertFalse((self.root / 'deployed').exists())

    def test_matching_pair_is_installed_privately_and_recreation_requested(self):
        self.certificate_for('demo.example.com')
        outcome = self.install()
        self.assertEqual(outcome.returncode, 0, outcome.stderr)
        self.assertEqual(self.certificate.read_bytes(), (self.lineage / 'fullchain.pem').read_bytes())
        self.assertEqual(self.key.read_bytes(), (self.lineage / 'privkey.pem').read_bytes())
        self.assertEqual(self.key.stat().st_mode & 0o777, 0o600)
        self.assertEqual((self.root / 'deployed').read_text(), 'renew-tls')


if __name__ == '__main__':
    unittest.main()
