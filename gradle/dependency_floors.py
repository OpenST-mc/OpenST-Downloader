import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MAVEN = 'https://maven.fabricmc.net/'
GROUP = MAVEN + 'net/fabricmc/'
API = GROUP + 'fabric-api/'
LIFECYCLE = 'net/fabricmc/fabric/api/client/event/lifecycle/v1/'
CACHE = ROOT / 'build' / 'dependency-evidence'


def version(value):
  number = value.split('+', 1)[0]
  if not re.fullmatch(r'\d+\.\d+(?:\.\d+)?', number):
    raise ValueError(f'Not a fixed release version: {value}')
  return tuple(int(part) for part in number.split('.'))


def inspect_api(data, dependencies=()):
  classes = set()
  with zipfile.ZipFile(io.BytesIO(data)) as jar:
    metadata = json.loads(jar.read('fabric.mod.json'))
    classes.update(name for name in jar.namelist() if name.endswith('.class'))
    for entry in metadata.get('jars', []):
      with zipfile.ZipFile(io.BytesIO(jar.read(entry['file']))) as nested:
        classes.update(name for name in nested.namelist() if name.endswith('.class'))
  for dependency in dependencies:
    with zipfile.ZipFile(io.BytesIO(dependency)) as jar:
      classes.update(name for name in jar.namelist() if name.endswith('.class'))
  return metadata, classes


def require_api(classes, minecraft):
  key = ('keymapping/v1/KeyMappingHelper' if version(minecraft) >= (26, 1)
    else 'keybinding/v1/KeyBindingHelper')
  required = [LIFECYCLE + 'ClientLifecycleEvents.class',
    LIFECYCLE + 'ClientTickEvents.class',
    'net/fabricmc/fabric/api/client/' + key + '.class']
  missing = sorted(set(required) - classes)
  if missing:
    raise ValueError(f'{minecraft}: missing used Fabric API classes: {missing}')


def require_java(mixin_class, asm_class, target_java):
  mixin_level = f'JAVA_{target_java}'.encode()
  asm_level = f'V{target_java}'.encode()
  if mixin_level not in mixin_class:
    raise ValueError(f'Mixin does not declare {mixin_level.decode()}')
  if asm_level not in asm_class:
    raise ValueError(f'ASM does not declare {asm_level.decode()}')


def download(url, refresh=False):
  destination = CACHE / hashlib.sha256(url.encode()).hexdigest()
  if not refresh and destination.exists():
    return destination.read_bytes()
  with urllib.request.urlopen(url, timeout=30) as response:
    data = response.read()
  CACHE.mkdir(parents=True, exist_ok=True)
  destination.write_bytes(data)
  return data


def artifact(group, name, release, extension='jar', refresh=False):
  url = f'{group}{name}/{release}/{name}-{release}.{extension}'
  return download(url, refresh)


def api_artifact(release, refresh):
  data = artifact(API, 'fabric-api', release, refresh=refresh)
  metadata, classes = inspect_api(data)
  if metadata.get('jars'):
    return metadata, classes
  # 旧版 Maven 聚合包通过 POM 引用模块，不能把空壳误判为没有客户端 API。
  pom = ET.fromstring(artifact(API, 'fabric-api', release, 'pom', refresh))
  namespace = {'m': 'http://maven.apache.org/POM/4.0.0'}
  dependencies = []
  for dependency in pom.findall('./m:dependencies/m:dependency', namespace):
    name = dependency.find('m:artifactId', namespace).text
    if name not in ['fabric-key-binding-api-v1', 'fabric-lifecycle-events-v1']:
      continue
    module_version = dependency.find('m:version', namespace).text
    dependencies.append(artifact(API, name, module_version, refresh=refresh))
  return inspect_api(data, dependencies)


def verify_target(minecraft, target, matrix, refresh=False):
  minimum = target['minFabricApi']
  loader = target['minLoader']
  evidence = target['dependencyEvidence']
  if not minimum.endswith('+' + minecraft):
    raise ValueError(f'{minecraft}: minimum API is not the canonical game artifact')
  if version(minimum) > version(target['fabricApi']):
    raise ValueError(f'{minecraft}: minimum API rejects the current profile')
  if version(loader) > version(target['loader']):
    raise ValueError(f'{minecraft}: minimum Loader rejects the current profile')
  metadata, classes = api_artifact(minimum, refresh)
  require_api(classes, minecraft)
  if metadata['id'] != target['fabricApiId']:
    raise ValueError(f'{minecraft}: minimum Fabric API ID changed')
  for dependency, key in [('minecraft', 'minecraft'), ('java', 'java'),
      ('fabricloader', 'apiLoader')]:
    if metadata['depends'][dependency] != evidence[key]:
      raise ValueError(f'{minecraft}: official API {dependency} evidence changed')
  api_loader = evidence['apiLoader']
  if not re.fullmatch(r'>=\d+\.\d+\.\d+', api_loader):
    raise ValueError(f'{minecraft}: unsupported API Loader constraint: {api_loader}')
  if version(loader) < version(api_loader[2:]):
    raise ValueError(f'{minecraft}: Loader is below the API distribution floor')
  source_url = matrix['sources']['fabricSource'] + minimum + '/gradle.properties'
  source = download(source_url, refresh).decode()
  source_game = re.search(r'^minecraft_version\s*=\s*(\S+)', source, re.M)
  if not source_game or source_game.group(1) != evidence['sourceMinecraft']:
    raise ValueError(f'{minecraft}: official API source provenance changed')
  current, current_classes = api_artifact(target['fabricApi'], refresh)
  require_api(current_classes, minecraft)
  if target['fabricApiId'] not in [current['id'], *current.get('provides', [])]:
    raise ValueError(f'{minecraft}: current API does not provide the manifest dependency ID')
  installer = json.loads(artifact(GROUP, 'fabric-loader', loader, 'json', refresh))
  libraries = [entry['name'] for entry in installer['libraries']['common']]
  expected = matrix['loaderEvidence'][loader]
  mixin = expected['mixin']
  asm = expected['asm']
  if f'net.fabricmc:sponge-mixin:{mixin}' not in libraries:
    raise ValueError(f'{minecraft}: official Loader Mixin distribution changed')
  if f'org.ow2.asm:asm:{asm}' not in libraries:
    raise ValueError(f'{minecraft}: official Loader ASM distribution changed')
  mixin_data = artifact(GROUP, 'sponge-mixin', mixin, refresh=refresh)
  asm_data = artifact(MAVEN + 'org/ow2/asm/', 'asm', asm, refresh=refresh)
  with zipfile.ZipFile(io.BytesIO(mixin_data)) as jar:
    mixin_class = jar.read('org/spongepowered/asm/mixin/MixinEnvironment$CompatibilityLevel.class')
  with zipfile.ZipFile(io.BytesIO(asm_data)) as jar:
    asm_class = jar.read('org/objectweb/asm/Opcodes.class')
  require_java(mixin_class, asm_class, target['java'])
  print(f'{minecraft}: Loader {loader}; API {minimum}; source {source_game.group(1)}')


def main():
  parser = argparse.ArgumentParser(description='Verify dependency floors from official artifacts')
  parser.add_argument('--minecraft', action='append', help='Limit to a canonical Minecraft target')
  parser.add_argument('--refresh', action='store_true', help='Ignore downloaded evidence cache')
  arguments = parser.parse_args()
  matrix = json.loads((ROOT / 'gradle' / 'minecraft-targets.json').read_text(encoding='utf-8'))
  for minecraft in arguments.minecraft or matrix['targets']:
    if minecraft not in matrix['targets']:
      parser.error(f'Not a canonical Minecraft target: {minecraft}')
    verify_target(minecraft, matrix['targets'][minecraft], matrix, arguments.refresh)


if __name__ == '__main__':
  main()
