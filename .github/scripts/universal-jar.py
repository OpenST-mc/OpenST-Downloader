"""Assemble CI Artifacts-mc<mc>-linux-x64/*.jar or explicit build/versions/<mc>/libs.

Usage: python .github/scripts/universal-jar.py assemble --input <root> --output <jar>
Build: python .github/scripts/universal-jar.py build [--output <jar>] [--gradle-arg=--offline]
The build command invokes the wrapper once per canonical target, outside Gradle.
"""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib


ROOT = Path(__file__).resolve().parents[2]
MOD_ID = 'openst_downloader'
INDEX = 'META-INF/openst_downloader/universal.json'
STAMP = (1980, 1, 1, 0, 0, 0)
FORBIDDEN = ('net/minecraft/', 'com/mojang/', 'net/fabricmc/loader/',
  'net/fabricmc/fabric/', 'net/fabricmc/api/')
ENTRYPOINTS = {
  'main': ['org.openst.downloader.OpenSTDownloader'],
  'client': ['org.openst.downloader.client.OpenSTDownloaderClient'],
  'modmenu': ['org.openst.downloader.client.integration.ModMenuIntegration']
}


class BundleError(ValueError):
  pass


def require(condition, message):
  if not condition:
    raise BundleError(message)


def no_duplicate_keys(pairs):
  result = {}
  for key, value in pairs:
    require(key not in result, 'duplicate JSON key: ' + key)
    result[key] = value
  return result


def parse_json(data, label):
  try:
    result = json.loads(data, object_pairs_hook=no_duplicate_keys)
  except (ValueError, UnicodeError) as error:
    raise BundleError('invalid metadata ' + label + ': ' + str(error)) from error
  require(isinstance(result, dict), 'metadata must be an object: ' + label)
  return result


def json_bytes(value):
  return (json.dumps(value, ensure_ascii=False, indent=2) + '\n').encode('utf-8')


def configuration(root):
  try:
    matrix = parse_json((root / 'gradle/minecraft-targets.json').read_bytes(), 'matrix')
    targets = matrix['targets']
    properties = (root / 'gradle.properties').read_text(encoding='utf-8')
  except (OSError, KeyError) as error:
    raise BundleError('cannot read canonical configuration: ' + str(error)) from error
  versions = re.findall(r'^mod_version\s*=\s*(\S+)\s*$', properties, re.MULTILINE)
  require(len(versions) == 1, 'gradle.properties must declare one mod_version')
  version = versions[0]
  require(re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?', version),
    'mod_version must be a release version without Minecraft build metadata')
  require(isinstance(targets, dict) and targets, 'canonical target matrix is empty')
  for mc, target in targets.items():
    require(re.fullmatch(r'\d+(?:\.\d+)+', mc), 'invalid canonical target: ' + mc)
    require(isinstance(target, dict), 'invalid target metadata: ' + mc)
    require(type(target.get('java')) is int and target['java'] in (17, 21, 25),
      'invalid Java target: ' + mc)
    require(target.get('fabricApiId') in ('fabric', 'fabric-api'),
      'missing verified Fabric API identity: ' + mc)
    for key in ('minLoader', 'minFabricApi'):
      value = target.get(key)
      require(isinstance(value, str) and re.fullmatch(r'[0-9][0-9A-Za-z.+-]*', value),
        'missing verified dependency metadata ' + key + ': ' + mc)
  return version, targets


def production_name(version, mc):
  return MOD_ID + '-' + version + '+mc' + mc + '.jar'


def input_paths(input_root, root, version, targets):
  require(input_root.is_dir(), 'input root is not a directory: ' + str(input_root))
  local = input_root.resolve() == (root / 'build/versions').resolve()
  directories = {}
  if local:
    directories = {mc: input_root / mc / 'libs' for mc in targets}
  else:
    for entry in sorted(input_root.iterdir()):
      if not entry.name.startswith('Artifacts-'):
        require(not entry.is_file() or entry.suffix != '.jar',
          'production jars must be inside canonical artifact directories: ' + entry.name)
        continue
      match = re.fullmatch(r'Artifacts-mc(.+)-linux-x64', entry.name)
      require(match is not None and entry.is_dir(),
        'unexpected artifact layout: ' + entry.name)
      mc = match.group(1)
      require(mc in targets and mc not in directories, 'duplicate or unknown target: ' + mc)
      directories[mc] = entry
  paths = {}
  for mc in targets:
    require(mc in directories, 'missing production target artifact: ' + mc)
    directory = directories[mc]
    path = directory / production_name(version, mc)
    require(path.is_file() and not path.is_symlink(), 'missing production jar: ' + str(path))
    if not local:
      extras = [entry.name for entry in directory.iterdir()
        if entry.is_file() and entry.suffix == '.jar' and entry != path]
      require(not extras, 'duplicate or non-production jar for ' + mc + ': ' + str(extras))
    paths[mc] = path
  return paths


def archive_entries(data, label, java=None, depth=0):
  require(depth < 8, 'nested archive depth exceeds packaging contract: ' + label)
  entries = {}
  try:
    with zipfile.ZipFile(io.BytesIO(data)) as jar:
      require(bool(jar.infolist()), 'empty archive: ' + label)
      for info in jar.infolist():
        name = info.filename
        parts = PurePosixPath(name).parts
        require(name not in entries, 'duplicate archive member: ' + label + '!' + name)
        require(name and not name.startswith('/') and '\\' not in name
          and not any(part in ('..', '.') or ':' in part for part in parts),
          'unsafe archive path: ' + label + '!' + name)
        require(not info.flag_bits & 1, 'encrypted archive member: ' + label + '!' + name)
        require((info.external_attr >> 16) & 0o170000 != 0o120000,
          'symlink archive member: ' + label + '!' + name)
        require(not re.fullmatch(r'META-INF/[^/]+\.(SF|RSA|DSA|EC)', name, re.IGNORECASE),
          'signed archive cannot be repackaged: ' + label)
        if info.is_dir():
          continue
        content = jar.read(info)
        require(not name.startswith(FORBIDDEN), 'bundled game/loader/API class: ' + name)
        require(not re.search(r'(?:clientSmoke|client_smoke|/smoke/)', name),
          'client-smoke content in production archive: ' + name)
        if name.endswith('.class'):
          require(len(content) >= 8 and content[:4] == b'\xca\xfe\xba\xbe',
            'invalid class bytecode: ' + label + '!' + name)
          if java is not None:
            major = struct.unpack_from('>H', content, 6)[0]
            require(major <= java + 44, 'class bytecode exceeds Java target: ' + name)
        entries[name] = content
  except (OSError, zipfile.BadZipFile, RuntimeError, EOFError, zlib.error) as error:
    raise BundleError('invalid archive ' + label + ': ' + str(error)) from error
  metadata = parse_json(entries.get('fabric.mod.json', b'null'), label)
  require(metadata.get('schemaVersion') == 1, 'unsupported metadata schema: ' + label)
  require(isinstance(metadata.get('id'), str) and metadata['id'], 'missing mod id: ' + label)
  require(isinstance(metadata.get('version'), str) and metadata['version'],
    'missing mod version: ' + label)
  nested = metadata.get('jars', [])
  require(isinstance(nested, list), 'invalid nested library metadata: ' + label)
  nested_paths = set()
  for entry in nested:
    require(isinstance(entry, dict) and isinstance(entry.get('file'), str),
      'invalid nested library entry: ' + label)
    path = entry['file']
    require(path in entries and path.endswith('.jar'), 'missing nested library: ' + path)
    require(path not in nested_paths, 'duplicate nested library metadata: ' + path)
    nested_paths.add(path)
    archive_entries(entries[path], label + '!' + path, java, depth + 1)
  undeclared = [name for name in entries if name.endswith('.jar') and name not in nested_paths]
  require(not undeclared, 'undeclared bundled jar: ' + str(undeclared))
  return entries, metadata


def root_local_paths(metadata):
  result = set()
  icon = metadata.get('icon', {})
  require(isinstance(icon, (str, dict)), 'invalid icon metadata')
  paths = [icon] if isinstance(icon, str) else list(icon.values())
  mixins = metadata.get('mixins', [])
  require(isinstance(mixins, list), 'invalid mixin metadata')
  for entry in mixins:
    require(isinstance(entry, (str, dict)), 'invalid mixin resource metadata')
    paths.append(entry if isinstance(entry, str) else entry.get('config'))
  for key in ('accessWidener', 'classTweaker'):
    if key in metadata:
      paths.append(metadata[key])
  for path in paths:
    require(isinstance(path, str) and path, 'invalid mod-root-local resource metadata')
    result.add(path)
  return result


def read_variant(path, mc, target, version):
  try:
    data = path.read_bytes()
  except OSError as error:
    raise BundleError('cannot read production jar: ' + str(path)) from error
  entries, metadata = archive_entries(data, path.name, target['java'])
  require(metadata['id'] == MOD_ID, 'wrong production mod id: ' + path.name)
  require(metadata['version'] == version + '+mc' + mc,
    'wrong production metadata version: ' + path.name)
  require(metadata.get('environment', '*') == '*', 'wrong production environment: ' + mc)
  depends = metadata.get('depends', {})
  api_id = target['fabricApiId']
  expected = {
    'minecraft': '=' + mc, 'java': '>=' + str(target['java']),
    'fabricloader': '>=' + target['minLoader'], api_id: '>=' + target['minFabricApi']
  }
  require(isinstance(depends, dict), 'invalid dependency metadata: ' + mc)
  for key, value in expected.items():
    require(depends.get(key) == value, 'wrong dependency metadata ' + key + ': ' + mc)
  entrypoints = metadata.get('entrypoints', {})
  require(isinstance(entrypoints, dict), 'invalid entrypoint metadata: ' + mc)
  for key, value in ENTRYPOINTS.items():
    require(entrypoints.get(key) == value, 'missing production entrypoint metadata: ' + key)
    for classname in value:
      require(classname.replace('.', '/') + '.class' in entries,
        'missing production entrypoint class: ' + classname)
  for name in root_local_paths(metadata):
    require(name in entries, 'missing mod-root-local metadata resource: ' + str(name))
  return entries, metadata


def write_archive(destination, entries):
  with zipfile.ZipFile(destination, 'w', compression=zipfile.ZIP_DEFLATED,
      compresslevel=9) as jar:
    for name in sorted(entries):
      info = zipfile.ZipInfo(name, STAMP)
      info.create_system = 3
      info.external_attr = 0o100644 << 16
      info.compress_type = zipfile.ZIP_STORED if name.endswith('.jar') else zipfile.ZIP_DEFLATED
      jar.writestr(info, entries[name])


def archive_bytes(entries):
  output = io.BytesIO()
  write_archive(output, entries)
  return output.getvalue()


def canonical_library(data, label, java):
  entries, metadata = archive_entries(data, label, java)
  for entry in metadata.get('jars', []):
    path = entry['file']
    entries[path], _ = canonical_library(entries[path], label + '!' + path, java)
  return archive_bytes(entries), metadata


def bundle_entries(paths, targets, version):
  variants = {}
  contents = {}
  for mc, target in targets.items():
    entries, metadata = read_variant(paths[mc], mc, target, version)
    for name, data in entries.items():
      entries[name] = contents.setdefault(data, data)
    variants[mc] = entries, metadata
  outer = {}
  first_metadata = next(iter(variants.values()))[1]
  candidates = set.intersection(*(set(entries) for entries, _ in variants.values()))
  protected = set().union(*(root_local_paths(metadata) for _, metadata in variants.values()))
  shared = []
  for name in sorted(candidates):
    if not name.startswith('assets/') or name in protected:
      continue
    data = next(iter(variants.values()))[0][name]
    if all(entries[name] == data for entries, _ in variants.values()):
      outer[name] = data
      shared.append(name)
  libraries = {}
  canonical_libraries = {}
  identities = {}
  target_index = {}
  variant_paths = []
  for mc, (entries, metadata) in variants.items():
    for entry in metadata.pop('jars', []):
      data = entries.pop(entry['file'])
      if data not in canonical_libraries:
        canonical_libraries[data] = canonical_library(data, entry['file'], targets[mc]['java'])
      data, library = canonical_libraries[data]
      require(library['id'] not in (MOD_ID, MOD_ID + '_bundle', 'fabricloader',
        'minecraft', 'java', 'fabric', 'fabric-api'),
        'cannot bundle protected mod id: ' + library['id'])
      digest = hashlib.sha256(data).hexdigest()
      identity = (library['id'], library['version'])
      require(identity not in identities or identities[identity] == digest,
        'different library bytes share mod id/version: ' + str(identity))
      identities[identity] = digest
      name = 'META-INF/jars/libraries/' + digest + '.jar'
      if name not in libraries:
        libraries[name] = {'file': name, 'id': library['id'], 'version': library['version'],
          'sha256': digest}
        outer[name] = data
      metadata['depends'].setdefault(library['id'], '=' + library['version'])
    for name in shared:
      del entries[name]
    entries['fabric.mod.json'] = json_bytes(metadata)
    name = 'META-INF/jars/variants/' + production_name(version, mc)
    data = archive_bytes(entries)
    outer[name] = data
    variant_paths.append(name)
    target_index[mc] = {'file': name, 'java': targets[mc]['java'],
      'sha256': hashlib.sha256(data).hexdigest(), 'minLoader': targets[mc]['minLoader'],
      'minFabricApi': targets[mc]['minFabricApi']}
  wrapper = {
    'schemaVersion': 1, 'id': MOD_ID + '_bundle', 'version': version,
    'name': 'OpenST-Downloader Universal',
    'description': 'Selects the OpenST-Downloader build for this Minecraft version.',
    'environment': '*',
    'depends': {'openst_downloader': '=' + version,
      'minecraft': ['=' + mc for mc in targets], 'java': '>=17'},
    'jars': [{'file': name} for name in sorted(variant_paths + list(libraries))],
    'custom': {'modmenu': {'badges': ['library'], 'parent': MOD_ID}}
  }
  for key in ('authors', 'contact', 'license'):
    if key in first_metadata:
      wrapper[key] = first_metadata[key]
  outer['fabric.mod.json'] = json_bytes(wrapper)
  outer[INDEX] = json_bytes({'schemaVersion': 1, 'version': version,
    'targets': target_index, 'libraries': [libraries[name] for name in sorted(libraries)],
    'sharedAssets': shared})
  return outer


def assemble(input_root, output, root=ROOT):
  root, input_root, output = Path(root), Path(input_root), Path(output)
  version, targets = configuration(root)
  paths = input_paths(input_root, root, version, targets)
  require(output.resolve() not in {path.resolve() for path in paths.values()},
    'output must not overwrite an input production jar')
  entries = bundle_entries(paths, targets, version)
  output.parent.mkdir(parents=True, exist_ok=True)
  temporary = None
  try:
    with tempfile.NamedTemporaryFile(prefix='.' + output.name + '.', suffix='.tmp',
        dir=output.parent, delete=False) as handle:
      temporary = Path(handle.name)
      write_archive(handle, entries)
      handle.flush()
      os.fsync(handle.fileno())
    os.replace(temporary, output)
  finally:
    if temporary is not None:
      temporary.unlink(missing_ok=True)
  return output


def build(output, gradle_args, root=ROOT):
  root = Path(root)
  version, targets = configuration(root)
  forbidden = ('-PmcVersion', '-PdependencyProfile', '-p', '--project-dir',
    '--include-build', '-I', '--init-script')
  require(not any(arg.startswith(forbidden) for arg in gradle_args),
    'Gradle arguments must not override target, project, or init scripts')
  wrapper = root / ('gradlew.bat' if os.name == 'nt' else 'gradlew')
  require(wrapper.is_file(), 'missing Gradle wrapper: ' + str(wrapper))
  prefix = [str(wrapper)]
  if os.name == 'nt':
    prefix = [os.environ.get('COMSPEC', 'cmd.exe'), '/d', '/c', str(wrapper)]
  for mc in targets:
    command = prefix + ['--no-daemon', '-PmcVersion=' + mc,
      '-PdependencyProfile=minimum'] + gradle_args + ['remapJar']
    subprocess.run(command, cwd=root, check=True)
  destination = Path(output) if output else root / 'build/libs' / (MOD_ID + '-' + version + '.jar')
  return assemble(root / 'build/versions', destination, root)


def main(argv=None):
  parser = argparse.ArgumentParser(description=__doc__,
    formatter_class=argparse.RawDescriptionHelpFormatter)
  commands = parser.add_subparsers(dest='command', required=True)
  assemble_parser = commands.add_parser('assemble', help='assemble all canonical production jars')
  assemble_parser.add_argument('--input', type=Path, required=True)
  assemble_parser.add_argument('--output', type=Path, required=True)
  build_parser = commands.add_parser('build', help='build every target sequentially, then assemble')
  build_parser.add_argument('--output', type=Path)
  build_parser.add_argument('--gradle-arg', action='append', default=[])
  args = parser.parse_args(argv)
  try:
    if args.command == 'assemble':
      output = assemble(args.input, args.output)
    else:
      output = build(args.output, args.gradle_arg)
  except (BundleError, OSError, subprocess.CalledProcessError) as error:
    parser.exit(1, 'universal jar: ' + str(error) + '\n')
  print('Universal jar: ' + str(output))


if __name__ == '__main__':
  main()
