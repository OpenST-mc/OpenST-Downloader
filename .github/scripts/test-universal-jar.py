import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile


SCRIPT = Path(__file__).with_name('universal-jar.py')
SPEC = importlib.util.spec_from_file_location('universal_jar', SCRIPT)
BUNDLE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BUNDLE)


def archive(entries, reverse=False):
  result = io.BytesIO()
  with zipfile.ZipFile(result, 'w', zipfile.ZIP_DEFLATED) as jar:
    for name in sorted(entries, reverse=reverse):
      jar.writestr(name, entries[name])
  return result.getvalue()


def encoded(value):
  return json.dumps(value).encode('utf-8')


def class_bytes(java):
  return b'\xca\xfe\xba\xbe' + struct.pack('>HH', 0, java + 44) + b'fixture'


class BundleTest(unittest.TestCase):
  def setUp(self):
    self.temp = tempfile.TemporaryDirectory()
    self.addCleanup(self.temp.cleanup)
    self.root = Path(self.temp.name)
    (self.root / 'gradle').mkdir()
    self.targets = {
      '1.19': {'java': 17, 'minLoader': '0.14.9', 'minFabricApi': '0.58.0+1.19',
        'fabricApiId': 'fabric'},
      '1.21': {'java': 21, 'minLoader': '0.15.11', 'minFabricApi': '0.100.1+1.21',
        'fabricApiId': 'fabric-api'},
      '26.4.1': {'java': 25, 'minLoader': '0.20.1', 'minFabricApi': '0.160.0+26.4.1',
        'fabricApiId': 'fabric-api'}
    }
    self.write_config()
    self.inputs = self.root / 'artifacts'
    self.inputs.mkdir()
    self.output = self.root / 'out' / 'openst_downloader-1.0.1.jar'
    self.library = archive({
      'fabric.mod.json': encoded({
        'schemaVersion': 1, 'id': 'example_library', 'version': '2.0.0',
        'custom': {'fabric-loom:generated': True}
      }),
      'example/Library.class': class_bytes(8)
    })
    for mc in self.targets:
      self.write_variant(mc)

  def write_config(self):
    (self.root / 'gradle' / 'minecraft-targets.json').write_bytes(encoded({
      'targets': self.targets
    }))
    (self.root / 'gradle.properties').write_text('mod_version=1.0.1\n', encoding='utf-8')

  def path(self, mc):
    directory = self.inputs / ('Artifacts-mc' + mc + '-linux-x64')
    directory.mkdir(exist_ok=True)
    return directory / ('openst_downloader-1.0.1+mc' + mc + '.jar')

  def entries(self, mc):
    target = self.targets[mc]
    api_id = target['fabricApiId']
    metadata = {
      'schemaVersion': 1, 'id': 'openst_downloader', 'version': '1.0.1+mc' + mc,
      'name': 'OpenST-Downloader', 'environment': '*', 'license': 'CC0-1.0',
      'icon': 'assets/openst_downloader/icon.png',
      'entrypoints': {
        'main': ['org.openst.downloader.OpenSTDownloader'],
        'client': ['org.openst.downloader.client.OpenSTDownloaderClient'],
        'modmenu': ['org.openst.downloader.client.integration.ModMenuIntegration']
      },
      'mixins': ['openst_downloader.mixins.json'],
      'depends': {
        'minecraft': '=' + mc, 'java': '>=' + str(target['java']),
        'fabricloader': '>=' + target['minLoader'],
        api_id: '>=' + target['minFabricApi']
      },
      'jars': [{'file': 'META-INF/jars/example-library.jar'}]
    }
    return {
      'fabric.mod.json': encoded(metadata),
      'META-INF/jars/example-library.jar': self.library,
      'assets/openst_downloader/icon.png': b'icon-bytes',
      'assets/openst_downloader/lang/en_us.json': b'{"key":"value"}',
      'assets/openst_downloader/target.txt': mc.encode(),
      'openst_downloader.mixins.json': b'{"package":"org.openst.downloader.mixin"}',
      'LICENSE_openst_downloader': b'license-bytes',
      'org/openst/downloader/OpenSTDownloader.class': class_bytes(target['java']),
      'org/openst/downloader/client/OpenSTDownloaderClient.class': class_bytes(target['java']),
      'org/openst/downloader/client/integration/ModMenuIntegration.class':
        class_bytes(target['java'])
    }

  def write_variant(self, mc, entries=None, reverse=False):
    self.path(mc).write_bytes(archive(entries or self.entries(mc), reverse))

  def assemble(self):
    BUNDLE.assemble(self.inputs, self.output, self.root)

  def assert_refused(self, pattern):
    self.output.parent.mkdir(exist_ok=True)
    self.output.write_bytes(b'previous-release')
    with self.assertRaisesRegex(BUNDLE.BundleError, pattern):
      self.assemble()
    self.assertEqual(self.output.read_bytes(), b'previous-release')
    self.assertEqual(sorted(p.name for p in self.output.parent.iterdir()),
      ['openst_downloader-1.0.1.jar'])

  def test_deduplicates_resources_without_moving_game_classes_or_breaking_dependencies(self):
    self.assemble()
    with zipfile.ZipFile(self.output) as outer:
      metadata = json.loads(outer.read('fabric.mod.json'))
      self.assertEqual(metadata['depends']['openst_downloader'], '=1.0.1')
      self.assertEqual(metadata['depends']['minecraft'], ['=1.19', '=1.21', '=26.4.1'])
      self.assertFalse(any(name.endswith('.class') for name in outer.namelist()))
      libraries = [entry['file'] for entry in metadata['jars']
        if entry['file'].startswith('META-INF/jars/libraries/')]
      self.assertEqual(len(libraries), 1)
      with zipfile.ZipFile(io.BytesIO(outer.read(libraries[0]))) as library:
        self.assertEqual(library.read('example/Library.class'), class_bytes(8))
        self.assertEqual(json.loads(library.read('fabric.mod.json'))['id'], 'example_library')
      self.assertEqual(outer.read('assets/openst_downloader/lang/en_us.json'),
        b'{"key":"value"}')
      for mc in self.targets:
        name = 'META-INF/jars/variants/openst_downloader-1.0.1+mc' + mc + '.jar'
        with zipfile.ZipFile(io.BytesIO(outer.read(name))) as variant:
          original = self.entries(mc)
          variant_metadata = json.loads(variant.read('fabric.mod.json'))
          self.assertEqual(variant_metadata['id'], 'openst_downloader')
          self.assertEqual(variant_metadata['entrypoints'],
            json.loads(original['fabric.mod.json'])['entrypoints'])
          self.assertEqual(variant_metadata['depends']['example_library'], '=2.0.0')
          self.assertNotIn('jars', variant_metadata)
          self.assertEqual(variant.read('assets/openst_downloader/icon.png'), b'icon-bytes')
          self.assertEqual(variant.read('assets/openst_downloader/target.txt'), mc.encode())
          self.assertNotIn('assets/openst_downloader/lang/en_us.json', variant.namelist())
          self.assertEqual(variant.read('org/openst/downloader/OpenSTDownloader.class'),
            original['org/openst/downloader/OpenSTDownloader.class'])

  def test_legacy_api_identity_is_taken_from_verified_target_metadata(self):
    self.targets['1.19.2'] = {'java': 17, 'minLoader': '0.14.8',
      'minFabricApi': '0.58.6+1.19.2', 'fabricApiId': 'fabric'}
    self.write_config()
    self.write_variant('1.19.2')
    self.assemble()
    with zipfile.ZipFile(self.output) as outer:
      nested = 'META-INF/jars/variants/openst_downloader-1.0.1+mc1.19.2.jar'
      with zipfile.ZipFile(io.BytesIO(outer.read(nested))) as variant:
        metadata = json.loads(variant.read('fabric.mod.json'))
        self.assertEqual(metadata['depends']['fabric'], '>=0.58.6+1.19.2')
        self.assertNotIn('fabric-api', metadata['depends'])

  def test_output_is_identical_despite_input_zip_order_and_timestamps(self):
    self.assemble()
    expected = self.output.read_bytes()
    for mc in self.targets:
      self.write_variant(mc, reverse=True)
      os.utime(self.path(mc), (1234567890, 1234567890))
    self.assemble()
    self.assertEqual(self.output.read_bytes(), expected)
    with zipfile.ZipFile(self.output) as outer:
      self.assertEqual(outer.namelist(), sorted(outer.namelist()))
      self.assertTrue(all(info.date_time == (1980, 1, 1, 0, 0, 0)
        for info in outer.infolist()))

  def test_equivalent_nested_libraries_with_different_zip_layouts_are_deduplicated(self):
    self.assemble()
    expected = self.output.read_bytes()
    with zipfile.ZipFile(io.BytesIO(self.library)) as library:
      members = {name: library.read(name) for name in library.namelist()}
    for mc in self.targets:
      entries = self.entries(mc)
      entries['META-INF/jars/example-library.jar'] = archive(members, reverse=True)
      self.write_variant(mc, entries)
    self.assemble()
    self.assertEqual(self.output.read_bytes(), expected)

  def test_missing_target_does_not_replace_release_or_use_local_stale_copy(self):
    stale = self.root / 'build' / 'versions' / '1.19' / 'libs'
    stale.mkdir(parents=True)
    shutil.copyfile(self.path('1.19'), stale / self.path('1.19').name)
    shutil.rmtree(self.path('1.19').parent)
    self.assert_refused('1.19')

  def test_duplicate_target_artifact_is_not_silently_selected(self):
    extra = self.inputs / 'Artifacts-mc1.19-windows-x64'
    extra.mkdir()
    shutil.copyfile(self.path('1.19'), extra / self.path('1.19').name)
    self.assert_refused('artifact|target|layout')

  def test_sources_dev_and_client_smoke_cannot_substitute_for_production(self):
    for classifier in ('sources', 'dev', 'client-smoke'):
      with self.subTest(classifier=classifier):
        path = self.path('1.19')
        substitute = path.with_name(path.stem + '-' + classifier + '.jar')
        path.rename(substitute)
        self.assert_refused('production|jar|missing')
        substitute.rename(path)

  def test_metadata_tampering_is_rejected_before_publication(self):
    mutations = [
      ('id', 'another_mod'), ('version', '1.0.2+mc1.19'),
      ('depends.minecraft', '*'), ('depends.minecraft', '=1.21'),
      ('depends.fabricloader', '*'), ('depends.fabric', '*'), ('depends.java', '>=8')
    ]
    for key, value in mutations:
      with self.subTest(key=key, value=value):
        entries = self.entries('1.19')
        metadata = json.loads(entries['fabric.mod.json'])
        owner = metadata
        parts = key.split('.')
        for part in parts[:-1]:
          owner = owner[part]
        owner[parts[-1]] = value
        entries['fabric.mod.json'] = encoded(metadata)
        self.write_variant('1.19', entries)
        self.assert_refused('metadata|depend|version|id|minecraft|java')
    self.write_variant('1.19')

  def test_empty_corrupt_and_classless_archives_are_rejected(self):
    for data in (b'', b'not a zip', archive({'fabric.mod.json': b'{}'})):
      with self.subTest(data=data[:16]):
        self.path('1.19').write_bytes(data)
        self.assert_refused('archive|metadata|id')

  def test_duplicate_zip_member_and_missing_nested_dependency_are_rejected(self):
    entries = self.entries('1.19')
    result = io.BytesIO(archive(entries))
    with zipfile.ZipFile(result, 'a') as jar:
      jar.writestr('fabric.mod.json', entries['fabric.mod.json'])
    self.path('1.19').write_bytes(result.getvalue())
    self.assert_refused('duplicate')
    del entries['META-INF/jars/example-library.jar']
    self.write_variant('1.19', entries)
    self.assert_refused('nested|library|missing')

  def test_corrupted_member_crc_is_not_repacked_as_valid_data(self):
    data = bytearray(archive(self.entries('1.19')))
    with zipfile.ZipFile(io.BytesIO(data)) as jar:
      info = jar.getinfo('org/openst/downloader/OpenSTDownloader.class')
      offset = info.header_offset
      name_size, extra_size = struct.unpack_from('<HH', data, offset + 26)
      data[offset + 30 + name_size + extra_size] ^= 0x40
    self.path('1.19').write_bytes(data)
    self.assert_refused('archive|CRC|decompress')

  def test_newer_bytecode_and_packaged_game_files_are_rejected(self):
    for name, value in (
        ('org/openst/downloader/OpenSTDownloader.class', class_bytes(25)),
        ('net/minecraft/client/Minecraft.class', class_bytes(17)),
        ('net/fabricmc/loader/impl/FabricLoaderImpl.class', class_bytes(8))):
      with self.subTest(name=name):
        entries = self.entries('1.19')
        entries[name] = value
        self.write_variant('1.19', entries)
        self.assert_refused('class|bytecode|bundl')

  def test_local_layout_uses_only_exact_per_target_production_paths(self):
    local = self.root / 'build' / 'versions'
    for mc in self.targets:
      libs = local / mc / 'libs'
      libs.mkdir(parents=True)
      shutil.copyfile(self.path(mc), libs / self.path(mc).name)
      (libs / (self.path(mc).stem + '-sources.jar')).write_bytes(b'source-sidecar')
    self.inputs = local
    self.assemble()
    with zipfile.ZipFile(self.output) as outer:
      self.assertEqual(json.loads(outer.read('fabric.mod.json'))['id'],
        'openst_downloader_bundle')

  def test_hoisted_library_keeps_existing_dependency_constraints(self):
    for mc in self.targets:
      entries = self.entries(mc)
      metadata = json.loads(entries['fabric.mod.json'])
      metadata['depends']['example_library'] = '>=1.0.0'
      entries['fabric.mod.json'] = encoded(metadata)
      self.write_variant(mc, entries)
    self.assemble()
    with zipfile.ZipFile(self.output) as outer:
      name = 'META-INF/jars/variants/openst_downloader-1.0.1+mc1.19.jar'
      with zipfile.ZipFile(io.BytesIO(outer.read(name))) as variant:
        metadata = json.loads(variant.read('fabric.mod.json'))
        self.assertEqual(metadata['depends']['example_library'], '>=1.0.0')

  def test_different_library_bytes_cannot_share_a_resolver_identity(self):
    entries = self.entries('1.19')
    entries['META-INF/jars/example-library.jar'] = archive({
      'fabric.mod.json': encoded({
        'schemaVersion': 1, 'id': 'example_library', 'version': '2.0.0'
      }),
      'example/Library.class': class_bytes(8) + b'different-implementation'
    })
    self.write_variant('1.19', entries)
    self.assert_refused('library bytes|id/version')

  def install_fake_wrapper(self, failing_target=''):
    script = self.root / 'fake-gradle.py'
    script.write_text(
      'import os, pathlib, shutil, sys\n'
      'root = pathlib.Path(__file__).parent\n'
      'if "-PdependencyProfile=minimum" not in sys.argv:\n'
      '  sys.exit(9)\n'
      'mc = next(arg.split("=", 1)[1] for arg in sys.argv if arg.startswith("-PmcVersion="))\n'
      'lock = root / "child-active"\n'
      'descriptor = os.open(lock, os.O_CREAT | os.O_EXCL | os.O_WRONLY)\n'
      'os.close(descriptor)\n'
      'with (root / "children.log").open("a") as log:\n'
      '  print("start " + mc, file=log)\n'
      '  if mc == ' + repr(failing_target) + ':\n'
      '    sys.exit(7)\n'
      '  source = root / "artifacts" / ("Artifacts-mc" + mc + "-linux-x64")\n'
      '  destination = root / "build" / "versions" / mc / "libs"\n'
      '  destination.mkdir(parents=True, exist_ok=True)\n'
      '  for jar in source.glob("*.jar"):\n'
      '    shutil.copyfile(jar, destination / jar.name)\n'
      '  print("finish " + mc, file=log)\n'
      'lock.unlink()\n', encoding='utf-8')
    if os.name == 'nt':
      wrapper = self.root / 'gradlew.bat'
      wrapper.write_text('@"' + sys.executable + '" "' + str(script) + '" %*\n',
        encoding='utf-8')
    else:
      wrapper = self.root / 'gradlew'
      wrapper.write_text('#!/bin/sh\nexec "' + sys.executable + '" "' + str(script)
        + '" "$@"\n', encoding='utf-8')
      wrapper.chmod(0o755)

  def test_build_driver_completes_each_target_before_assembly(self):
    self.install_fake_wrapper()
    BUNDLE.build(self.output, [], self.root)
    expected = []
    for mc in self.targets:
      expected.extend(['start ' + mc, 'finish ' + mc])
    self.assertEqual((self.root / 'children.log').read_text().splitlines(), expected)
    with zipfile.ZipFile(self.output) as outer:
      self.assertEqual(json.loads(outer.read('fabric.mod.json'))['id'],
        'openst_downloader_bundle')

  def test_build_driver_stops_on_child_failure_without_publishing(self):
    self.install_fake_wrapper('1.21')
    self.output.parent.mkdir(exist_ok=True)
    self.output.write_bytes(b'previous-release')
    with self.assertRaises(subprocess.CalledProcessError):
      BUNDLE.build(self.output, [], self.root)
    self.assertEqual(self.output.read_bytes(), b'previous-release')
    self.assertEqual((self.root / 'children.log').read_text().splitlines(),
      ['start 1.19', 'finish 1.19', 'start 1.21'])

  def test_matrix_expansion_requires_every_canonical_target(self):
    canonical = Path(__file__).resolve().parents[2] / 'gradle' / 'minecraft-targets.json'
    matrix = json.loads(canonical.read_text(encoding='utf-8'))['targets']
    self.targets = {mc: {
      'java': target['java'], 'minLoader': '0.14.9', 'minFabricApi': '0.1.0',
      'fabricApiId': target['fabricApiId']
    } for mc, target in matrix.items()}
    self.write_config()
    for mc in self.targets:
      self.write_variant(mc)
    self.assemble()
    with zipfile.ZipFile(self.output) as outer:
      variants = [entry for entry in json.loads(outer.read('fabric.mod.json'))['jars']
        if '/variants/' in entry['file']]
      self.assertEqual({Path(item['file']).stem.split('+mc')[1] for item in variants},
        set(matrix))
    self.path(next(reversed(self.targets))).unlink()
    self.assert_refused('missing|production')


if __name__ == '__main__':
  unittest.main()
