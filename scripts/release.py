#!/usr/bin/env python3
"""Build and verify source-free deployment bundles; manage release metadata on the host."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile

FILES = (
    'infra/compose.runtime.json', 'infra/.env.example',
    'infra/nginx/barb-relay.conf', 'infra/nginx/cloudflare-realip.conf',
    'scripts/deploy.sh', 'scripts/backup.sh', 'scripts/install_tls.sh',
    'scripts/deployment_common.sh', 'scripts/release.py',
)
SERVICES = {'postgres', 'rabbitmq', 'redis', 'core', 'delivery', 'ui', 'nginx'}
TAG = re.compile(r'sha-([0-9a-f]{40})-([1-9][0-9]*)-([1-9][0-9]*)')
PREFIX = re.compile(r'ghcr\.io/[a-z0-9][a-z0-9._/-]*/')


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def atomic_text(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(descriptor, 'w') as output:
            output.write(text)
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def manifest(directory):
    directory = Path(directory)
    data = json.loads((directory / 'release.json').read_text())
    match = TAG.fullmatch(data['release_tag'])
    if (data['schema_version'] != 1 or not match or match[1] != data['revision']
            or not PREFIX.fullmatch(data['image_prefix'])
            or type(data['run_number']) is not int or data['run_number'] < 1
            or type(data['run_attempt']) is not int or data['run_attempt'] != int(match[3])):
        raise ValueError('Invalid release identity')
    if set(data['files']) != set(FILES) or set(data['images']) != {'core', 'delivery', 'ui'}:
        raise ValueError('Unexpected release files or images')
    for component, reference in data['images'].items():
        expected = re.escape(data['image_prefix'] + 'barb-relay-' + component) + r'@sha256:[0-9a-f]{64}'
        if not re.fullmatch(expected, reference):
            raise ValueError('Invalid image digest reference')
    actual = {str(path.relative_to(directory)) for path in directory.rglob('*') if path.is_file()}
    if actual != set(FILES) | {'release.json'} or any(path.is_symlink() for path in directory.rglob('*')):
        raise ValueError('Release contains unexpected files or symbolic links')
    for name, checksum in data['files'].items():
        if digest(directory / name) != checksum:
            raise ValueError('Release file checksum mismatch: ' + name)
    config = json.loads((directory / 'infra/compose.runtime.json').read_text())
    if set(config['services']) != SERVICES:
        raise ValueError('Unexpected production services')
    for name, service in config['services'].items():
        if 'build' in service or 'extends' in service:
            raise ValueError('Production bundles cannot contain build or extends directives')
        if name in data['images'] and service['image'] != data['images'][name]:
            raise ValueError('Configuration/image mismatch')
    if config['services']['nginx']['image'] != data['images']['ui']:
        raise ValueError('The edge must use the verified UI image')
    for component in ('core', 'delivery'):
        environment = config['services'][component]['environment']
        if (environment['OTEL_JAVAAGENT_ENABLED'] != 'false'
                or any(environment['OTEL_' + signal + '_EXPORTER'] != 'none' for signal in ('TRACES', 'METRICS', 'LOGS'))
                or environment['WEBHOOK_ALLOW_LOOPBACK'] != 'false'):
            raise ValueError('Unsafe production telemetry or destination configuration')
    return data


def runtime_config(source, images):
    """Resolve extends on the runner, preserving host-side environment interpolation."""
    raw = subprocess.check_output([
        'docker', 'compose', '--env-file', '/dev/null',
        '-f', str(source / 'infra/compose.yml'), '-f', str(source / 'infra/compose.prod.yml'),
        'config', '--no-interpolate', '--no-env-resolution', '--no-path-resolution', '--format', 'json',
    ], cwd=source)
    model = json.loads(raw)
    config = {key: model[key] for key in ('name', 'networks', 'volumes', 'secrets')}
    config['services'] = {name: service for name, service in model['services'].items() if name in SERVICES}
    config['volumes'] = {name: {} for name in ('postgres_data', 'rabbitmq_data', 'redis_data')}
    config['networks'] = {'default': {}}
    used_secrets = {item['source'] for service in config['services'].values() for item in service.get('secrets', [])}
    config['secrets'] = {name: {'file': value['file']} for name, value in model['secrets'].items() if name in used_secrets}
    for name, service in config['services'].items():
        service.pop('build', None)
        if name in images:
            service['image'] = images[name]
        if name == 'nginx':
            service['image'] = images['ui']
            for mount in service['volumes']:
                if mount['target'] == '/var/www/acme':
                    mount.clear()
                    mount.update(type='bind', source='${ACME_WEBROOT:-../.local/acme}', target='/var/www/acme', read_only=True)
                else:
                    mount['source'] = '${BARB_RELAY_RELEASE_DIR:?Release directory required}/infra/nginx/' + Path(mount['source']).name
        if name in ('core', 'delivery'):
            service['environment'].update(OTEL_JAVAAGENT_ENABLED='false', OTEL_TRACES_EXPORTER='none',
                                          OTEL_METRICS_EXPORTER='none', OTEL_LOGS_EXPORTER='none')
    return config


def build(source, output, revision, tag, run_number, images_file):
    if subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=source, text=True).strip() != revision:
        raise ValueError('Bundle revision does not match checked-out source')
    subprocess.run(['git', 'diff', '--exit-code', 'HEAD', '--', 'scripts', 'infra'], cwd=source,
                   check=True, stdout=subprocess.DEVNULL)
    match = TAG.fullmatch(tag)
    if not match or match[1] != revision:
        raise ValueError('Release tag does not match verified revision')
    prefix = 'ghcr.io/' + os.environ['GITHUB_REPOSITORY'].lower() + '/'
    inspected = json.loads(images_file.read_text())
    images = {}
    for component in ('core', 'delivery', 'ui'):
        candidates = [image for image in inspected if 'barb-relay-' + component + ':ci' in image.get('RepoTags', [])]
        if len(candidates) != 1 or candidates[0]['Config']['Labels'].get('org.opencontainers.image.revision') != revision:
            raise ValueError('Verified image revision mismatch: ' + component)
        references = [reference for reference in candidates[0].get('RepoDigests', [])
                      if reference.startswith(prefix + 'barb-relay-' + component + '@sha256:')]
        if len(references) != 1:
            raise ValueError('Published digest missing or ambiguous: ' + component)
        images[component] = references[0]
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='barb-release-') as temporary:
        directory = Path(temporary)
        for name in FILES:
            target = directory / name
            target.parent.mkdir(parents=True, exist_ok=True)
            if name != 'infra/compose.runtime.json':
                shutil.copyfile(source / name, target)
        (directory / 'infra/compose.runtime.json').write_text(json.dumps(runtime_config(source, images), indent=2) + '\n')
        data = dict(schema_version=1, revision=revision, release_tag=tag, run_number=run_number,
                    run_attempt=int(match[3]), image_prefix=prefix, images=images,
                    files={name: digest(directory / name) for name in FILES})
        (directory / 'release.json').write_text(json.dumps(data, indent=2) + '\n')
        manifest(directory)
        archive = output / 'barb-relay-deployment.tar.gz'
        with tarfile.open(archive, 'w:gz') as bundle:
            for name in (*FILES, 'release.json'):
                bundle.add(directory / name, arcname=name, recursive=False)
        (output / 'barb-relay-deployment.sha256').write_text(digest(archive) + '  ' + archive.name + '\n')
    print('Created source-free deployment bundle: ' + tag)


def install(archive, checksum, home):
    if not re.fullmatch(r'[0-9a-f]{64}', checksum) or digest(archive) != checksum:
        raise ValueError('Deployment archive checksum mismatch')
    releases = home / 'releases'
    releases.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.incoming-', dir=releases) as temporary:
        directory = Path(temporary) / 'release'
        directory.mkdir()
        with tarfile.open(archive) as bundle:
            members = bundle.getmembers()
            if ({item.name for item in members} != set(FILES) | {'release.json'}
                    or len(members) != len(FILES) + 1
                    or any(not item.isfile() or item.size > 2_000_000 for item in members)):
                raise ValueError('Unexpected archive entries')
            for item in members:
                target = directory / item.name
                target.parent.mkdir(parents=True, exist_ok=True)
                with bundle.extractfile(item) as content, target.open('wb') as output:
                    shutil.copyfileobj(content, output)
                target.chmod(0o755 if item.name.startswith('scripts/') else 0o644)
        data = manifest(directory)
        target = releases / data['release_tag']
        if target.exists():
            if manifest(target) != data:
                raise ValueError('Existing release cannot be overwritten')
        else:
            directory.rename(target)
        print('Installed verified release: ' + str(target))


def guard(home, directory):
    """Caller holds the host deployment lock; retain the high-water mark even after failure."""
    data = manifest(directory)
    state = home / '.local/latest-deployment.json'
    if state.exists():
        previous = json.loads(state.read_text())
        incoming = (data['run_number'], data['run_attempt'])
        accepted = (previous['run_number'], previous['run_attempt'])
        if incoming < accepted or incoming == accepted and data['release_tag'] != previous['release_tag']:
            raise ValueError('Refusing a stale deployment; use explicit rollback for an older release')
    atomic_text(state, json.dumps({key: data[key] for key in ('run_number', 'run_attempt', 'release_tag')}) + '\n')


def activate(home, directory):
    data = manifest(directory)
    directory = directory.resolve()
    if directory.parent != (home / 'releases').resolve():
        raise ValueError('Release must be installed beneath the deployment home')
    current = home / 'current'
    if current.is_symlink() and current.resolve() != directory:
        swap_link(home / 'previous', current.resolve())
    swap_link(current, directory)
    atomic_text(home / '.local/deployed-image-tag', data['release_tag'] + '\n')


def swap_link(target, destination):
    temporary = target.with_name('.' + target.name + '-' + str(os.getpid()))
    try:
        temporary.symlink_to(destination)
        os.replace(temporary, target)
    finally:
        temporary.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest='action', required=True)
    package = actions.add_parser('build')
    package.add_argument('--source', type=Path, default=Path(__file__).resolve().parents[1])
    package.add_argument('--output', type=Path, required=True)
    package.add_argument('--revision', required=True)
    package.add_argument('--tag', required=True)
    package.add_argument('--run-number', type=int, required=True)
    package.add_argument('--images', type=Path, required=True)
    unpack = actions.add_parser('install')
    unpack.add_argument('archive', type=Path)
    unpack.add_argument('--sha256', required=True)
    unpack.add_argument('--home', type=Path, required=True)
    for name in ('metadata', 'guard', 'activate'):
        command = actions.add_parser(name)
        command.add_argument('directory', type=Path)
        if name != 'metadata':
            command.add_argument('--home', type=Path, required=True)
    arguments = parser.parse_args()
    if arguments.action == 'build':
        build(arguments.source.resolve(), arguments.output, arguments.revision, arguments.tag, arguments.run_number, arguments.images)
    elif arguments.action == 'install':
        install(arguments.archive, arguments.sha256, arguments.home.resolve())
    elif arguments.action == 'metadata':
        data = manifest(arguments.directory)
        for value in (data['release_tag'], data['revision'], data['image_prefix'],
                      data['images']['core'], data['images']['delivery'], data['images']['ui'],
                      data['run_number'], data['run_attempt']):
            print(value)
    elif arguments.action == 'guard':
        guard(arguments.home, arguments.directory)
    elif arguments.action == 'activate':
        activate(arguments.home, arguments.directory)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError, tarfile.TarError) as failure:
        raise SystemExit('Release verification failed: ' + str(failure))
