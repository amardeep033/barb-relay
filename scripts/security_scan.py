#!/usr/bin/env python3
"""Scan publishable source and built artifacts without reading ignored developer secrets."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / '.local/security/bin'
REPORTS = ROOT / '.local/security/reports'
CACHE = ROOT / '.local/security/cache'
SCANNERS = {'gitleaks': ('ghcr.io/gitleaks/gitleaks:v8.30.1@sha256:c00b6bd0aeb3071cbcb79009cb16a60dd9e0a7c60e2be9ab65d25e6bc8abbb7f', '/usr/bin/gitleaks'),
            'trivy': ('aquasec/trivy:0.77.0@sha256:6c905f47039ccead7e05e9c452b9a880e02d5a410d7eb6b70fa71fd9f7f54a36', '/usr/local/bin/trivy')}


def run(arguments, **options):
    return subprocess.run([str(argument) for argument in arguments], cwd=ROOT, check=True, **options)


def install():
    TOOLS.mkdir(parents=True, exist_ok=True)
    for name, (image, source) in SCANNERS.items():
        run(['docker', 'pull', image])
        container = 'barb-security-install-' + uuid.uuid4().hex[:12]
        try:
            run(['docker', 'create', '--name', container, image], stdout=subprocess.DEVNULL)
            run(['docker', 'cp', container + ':' + source, TOOLS / name])
            (TOOLS / name).chmod(0o755)
        finally:
            subprocess.run(['docker', 'rm', '-f', container], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        run([TOOLS / name, 'version'])


def snapshot(destination):
    names = subprocess.check_output(['git', 'ls-files', '--cached', '--others', '--exclude-standard', '-z'], cwd=ROOT)
    for name in names.decode().split('\0'):
        if not name:
            continue
        source = ROOT / name
        # Never follow a repository symlink into a developer's filesystem.
        relative = Path(name)
        linked = any(ROOT.joinpath(*relative.parts[:depth]).is_symlink()
                     for depth in range(1, len(relative.parts) + 1))
        if not linked and source.is_file():
            target = destination / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)


def index_snapshot(destination):
    entries = subprocess.check_output(['git', 'ls-files', '--stage', '-z'], cwd=ROOT)
    for entry in entries.decode().split('\0'):
        if not entry:
            continue
        metadata, name = entry.split('\t', 1)
        mode, object_id, stage = metadata.split()
        if mode not in ('100644', '100755') or stage != '0':
            continue
        target = destination / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(subprocess.check_output(['git', 'cat-file', 'blob', object_id], cwd=ROOT))


def secrets():
    failures = []
    with tempfile.TemporaryDirectory(prefix='barb-secret-snapshot-') as temporary:
        worktree = Path(temporary) / 'working-tree'
        staged = Path(temporary) / 'index'
        worktree.mkdir()
        staged.mkdir()
        snapshot(worktree)
        index_snapshot(staged)
        commands = [('working-tree', ['dir', str(worktree)]), ('index', ['dir', str(staged)])]
        committed = subprocess.run(['git', 'rev-parse', '--verify', 'HEAD'], cwd=ROOT,
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0
        if committed:
            commands.append(('history', ['git', '--log-opts=--all', str(ROOT)]))
        else:
            print('No commits yet; history scanning will run after the initial commit and in CI.', flush=True)
        for label, arguments in commands:
            report = REPORTS / ('secrets-' + label + '.json')
            report.unlink(missing_ok=True)
            result = subprocess.run([str(TOOLS / 'gitleaks'), *arguments, '--no-banner', '--redact=100',
                                     '--report-format=json', '--report-path=' + str(report)], cwd=ROOT,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            # Raw scanner output remains private; terminal output contains no matched secret material.
            (REPORTS / ('secrets-' + label + '.log')).write_text(result.stdout)
            if result.returncode not in (0, 1):
                raise RuntimeError('Gitleaks failed; inspect the private scanner log: ' + str(report.with_suffix('.log')))
            findings = json.loads(report.read_text()) if report.exists() else []
            print('Secret scan ' + label + ': ' + str(len(findings)) + ' finding(s)', flush=True)
            if result.returncode or findings:
                failures.append(label)
    if failures:
        raise RuntimeError('Secret scan blocked: ' + ', '.join(failures) + '. Review redacted reports before publishing.')


def summarize(report):
    document = json.loads(report.read_text())
    findings = [finding for result in document.get('Results', []) for finding in result.get('Vulnerabilities', [])]
    counts = Counter(finding['Severity'] for finding in findings)
    blockers = [finding for finding in findings if finding['Severity'] in ('HIGH', 'CRITICAL')]
    print(report.name + ': ' + json.dumps(dict(sorted(counts.items()))) + '; blocking=' + str(len(blockers)), flush=True)
    for finding in blockers:
        print('  ' + ' | '.join([finding['VulnerabilityID'], finding['Severity'], finding['PkgName'],
                                  finding.get('InstalledVersion', ''), 'fixed: ' + (finding.get('FixedVersion') or 'not available')]), flush=True)
    return bool(blockers)


def scan(arguments, label, expected_type=None):
    report = REPORTS / (label + '.json')
    report.unlink(missing_ok=True)
    run([TOOLS / 'trivy', *arguments, '--no-progress', '--cache-dir', CACHE, '--scanners', 'vuln', '--ignorefile', '',
         '--list-all-pkgs', '--format', 'json', '--output', report, '--timeout', '20m', '--exit-code', '0'])
    document = json.loads(report.read_text())
    if expected_type and not any(result.get('Type') == expected_type for result in document.get('Results', [])):
        raise RuntimeError('Required scan coverage missing: ' + expected_type + ' in ' + label)
    return summarize(report)


def dependencies():
    with tempfile.TemporaryDirectory(prefix='barb-dependencies-') as temporary:
        destination = Path(temporary)
        javascript = destination / 'javascript'
        java = destination / 'java'
        javascript.mkdir()
        java.mkdir()
        shutil.copyfile(ROOT / 'barb-relay-ui/package-lock.json', javascript / 'package-lock.json')
        shutil.copyfile(ROOT / 'barb-relay-ui/package.json', javascript / 'package.json')
        for service in ('core', 'delivery'):
            jars = list((ROOT / ('barb-relay-' + service) / 'target').glob('*.jar'))
            if len(jars) != 1:
                raise RuntimeError('Build the backend first: mvn verify')
            shutil.copyfile(jars[0], java / jars[0].name)
        # Filesystem mode handles lockfiles; rootfs mode inspects nested runtime JARs.
        blocked = scan(['filesystem', '--include-dev-deps', javascript], 'dependencies-npm', 'npm')
        blocked = scan(['rootfs', '--pkg-types', 'library', java], 'dependencies-java', 'jar') or blocked
        if blocked:
            raise RuntimeError('HIGH/CRITICAL dependency findings block publication; inspect dependency reports.')


def images(tag):
    blocked = False
    for service in ('core', 'delivery', 'ui'):
        image = 'barb-relay-' + service + ':' + tag
        blocked = scan(['image', '--image-src', 'docker', image], 'image-' + service,
                       'alpine' if service == 'ui' else 'jar') or blocked
    if blocked:
        raise RuntimeError('HIGH/CRITICAL container findings block publication; inspect image reports.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('check', choices=('install', 'secrets', 'dependencies', 'images'))
    parser.add_argument('--tag', default='ci', help='Local application image tag to scan')
    arguments = parser.parse_args()
    os.umask(0o077)
    REPORTS.mkdir(parents=True, exist_ok=True)
    CACHE.mkdir(parents=True, exist_ok=True)
    if arguments.check != 'install' and any(not (TOOLS / name).is_file() for name in SCANNERS):
        parser.error('Install pinned scanners first: python3 scripts/security_scan.py install')
    try:
        if arguments.check == 'images':
            images(arguments.tag)
        else:
            globals()[arguments.check]()
    except (RuntimeError, subprocess.CalledProcessError) as error:
        parser.exit(1, str(error) + '\n')


if __name__ == '__main__':
    main()
