import io
import json
from pathlib import Path
import sys
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).parent))
from dependency_floors import inspect_api, require_api, require_java


def archive(entries):
  output = io.BytesIO()
  with zipfile.ZipFile(output, 'w') as jar:
    for name, value in entries.items():
      jar.writestr(name, value)
  return output.getvalue()


def module(classes):
  return archive({name: b'public-api' for name in classes})


LIFECYCLE = 'net/fabricmc/fabric/api/client/event/lifecycle/v1/'
KEYBINDING = 'net/fabricmc/fabric/api/client/keybinding/v1/KeyBindingHelper.class'
KEYMAPPING = 'net/fabricmc/fabric/api/client/keymapping/v1/KeyMappingHelper.class'


class DependencyFloorTest(unittest.TestCase):
  def test_nested_lifecycle_and_key_apis_satisfy_the_client_imports(self):
    metadata = {'id': 'fabric-api', 'jars': [{'file': 'META-INF/jars/api.jar'}]}
    data = archive({
      'fabric.mod.json': json.dumps(metadata),
      'META-INF/jars/api.jar': module([
        LIFECYCLE + 'ClientLifecycleEvents.class',
        LIFECYCLE + 'ClientTickEvents.class', KEYMAPPING
      ])
    })
    _, classes = inspect_api(data)
    require_api(classes, '26.1')
    with self.assertRaisesRegex(ValueError, 'KeyBindingHelper'):
      require_api(classes, '1.21.11')

  def test_tick_only_api_does_not_cover_shutdown_lifecycle(self):
    classes = {LIFECYCLE + 'ClientTickEvents.class', KEYBINDING}
    with self.assertRaisesRegex(ValueError, 'ClientLifecycleEvents'):
      require_api(classes, '1.19')

  def test_legacy_maven_modules_supply_the_old_fabric_aggregator(self):
    data = archive({'fabric.mod.json': json.dumps({'id': 'fabric'})})
    dependencies = [module([
      LIFECYCLE + 'ClientLifecycleEvents.class',
      LIFECYCLE + 'ClientTickEvents.class', KEYBINDING
    ])]
    _, classes = inspect_api(data, dependencies)
    require_api(classes, '1.19.2')
    self.assertIn(KEYBINDING, classes)

  def test_java21_needs_mixin_support_not_only_new_asm(self):
    with self.assertRaisesRegex(ValueError, 'JAVA_21'):
      require_java(b'JAVA_17\0JAVA_18\0', b'V17\0V21\0', 21)
    require_java(b'JAVA_17\0JAVA_21\0', b'V17\0V21\0', 21)

  def test_java25_needs_matching_asm_as_well_as_mixin(self):
    with self.assertRaisesRegex(ValueError, 'V25'):
      require_java(b'JAVA_21\0JAVA_25\0', b'V21\0V24\0', 25)
    require_java(b'JAVA_21\0JAVA_25\0', b'V21\0V25\0', 25)


if __name__ == '__main__':
  unittest.main()
