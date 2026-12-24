"""Run Fabric's real resolver with an existing local loader runtime classpath.

python .github/scripts/test-universal-resolver.py --loader-classpath <classpath>
Add --jar <production-universal.jar> to exercise every canonical production variant.
No dependencies are downloaded. --java selects the JVM, including Java 17 safety runs.
"""

import argparse
import importlib.util
import os
from pathlib import Path
import subprocess
import unittest
import zipfile


SPEC = importlib.util.spec_from_file_location('bundle_contracts',
  Path(__file__).with_name('test-universal-jar.py'))
CONTRACTS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CONTRACTS)
OPTIONS = None

SOURCE = r'''
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.impl.discovery.*;
import net.fabricmc.loader.impl.game.GameProvider.BuiltinMod;
import net.fabricmc.loader.impl.metadata.*;

class BundleResolverContract {
  static final List<ModCandidateImpl> candidates = new ArrayList<>();
  static final VersionOverrides versions = new VersionOverrides();
  static DependencyOverrides dependencies;

  static Object call(String name, Object... args) throws Exception {
    for (Method method : ModCandidateImpl.class.getDeclaredMethods()) {
      if (method.getName().equals(name) && method.getParameterCount() == args.length) {
        method.setAccessible(true);
        return method.invoke(null, args);
      }
    }
    throw new NoSuchMethodException(name);
  }

  static LoaderModMetadata metadata(byte[] data, String name) throws Exception {
    for (Method method : ModMetadataParser.class.getMethods()) {
      if (!method.getName().equals("parseMetadata")) continue;
      Object[] args = {new ByteArrayInputStream(data), name, Collections.emptyList(),
        versions, dependencies};
      if (method.getParameterCount() == 6) {
        args = Arrays.copyOf(args, 6);
        args[5] = false;
      }
      return (LoaderModMetadata) method.invoke(null, args);
    }
    throw new NoSuchMethodException("parseMetadata");
  }

  static ModCandidateImpl candidate(byte[] data, String name, boolean root) throws Exception {
    Map<String, byte[]> entries = new HashMap<>();
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        entries.put(entry.getName(), zip.readAllBytes());
      }
    }
    LoaderModMetadata metadata = metadata(entries.get("fabric.mod.json"), name);
    List<ModCandidateImpl> children = new ArrayList<>();
    for (NestedJarEntry child : metadata.getJars()) {
      children.add(candidate(entries.get(child.getFile()), child.getFile(), false));
    }
    ModCandidateImpl result = (ModCandidateImpl) (root
      ? call("createPlain", Collections.singletonList(Path.of(name)), metadata, false, children)
      : call("createNested", name, -1L, metadata, false, children));
    candidates.add(result);
    return result;
  }

  static void link(ModCandidateImpl parent) throws Exception {
    Method addParent = ModCandidateImpl.class.getDeclaredMethod("addParent", ModCandidateImpl.class);
    addParent.setAccessible(true);
    for (ModCandidateImpl child : parent.getNestedMods()) {
      addParent.invoke(child, parent);
      link(child);
    }
  }

  static void builtin(String id, String version) throws Exception {
    var metadata = new BuiltinModMetadata.Builder(id, version).build();
    BuiltinMod builtin = new BuiltinMod(Collections.singletonList(Path.of(".")), metadata);
    candidates.add((ModCandidateImpl) call("createBuiltin", builtin, versions, dependencies));
  }

  public static void main(String[] args) throws Exception {
    new net.fabricmc.loader.impl.launch.knot.Knot(EnvType.CLIENT);
    dependencies = new DependencyOverrides(Path.of(args[1]));
    byte[] bundle = Files.readAllBytes(Path.of(args[0]));
    for (int i = 2; i < args.length; i += 6) {
      candidates.clear();
      ModCandidateImpl root = candidate(bundle, args[0], true);
      link(root);
      builtin("minecraft", args[i]);
      builtin("java", args[i + 1]);
      builtin("fabricloader", args[i + 2]);
      builtin("fabric", args[i + 3]);
      builtin("fabric-api", args[i + 3]);
      String expected = args[i + 4];
      String label = args[i + 5];
      List<ModCandidateImpl> selected;
      try {
        selected = ModResolver.resolve(candidates, EnvType.CLIENT, Collections.emptyMap());
      } catch (ModResolutionException error) {
        if (!expected.equals("FAIL")) throw error;
        System.out.println("REJECTED " + label);
        continue;
      }
      if (expected.equals("FAIL")) throw new AssertionError("Resolved unsupported " + label);
      List<ModCandidateImpl> chosen = new ArrayList<>();
      Set<String> ids = new HashSet<>();
      for (ModCandidateImpl mod : selected) {
        if (!ids.add(mod.getId())) throw new AssertionError("Duplicate selected mod ID");
        if (mod.getId().equals("openst_downloader")) chosen.add(mod);
      }
      if (chosen.size() != 1 || !chosen.get(0).getVersion().getFriendlyString().equals(expected)) {
        throw new AssertionError("Wrong candidate for " + label + ": " + chosen);
      }
      for (ModDependency dependency : chosen.get(0).getDependencies()) {
        if (dependency.getKind() == ModDependency.Kind.DEPENDS
            && !ids.contains(dependency.getModId())) {
          throw new AssertionError("Missing selected dependency " + dependency.getModId());
        }
      }
      System.out.println("SELECTED " + label + " " + expected);
    }
  }
}
'''


def candidate_type(classpath):
  found = set()
  for entry in classpath.split(os.pathsep):
    path = Path(entry)
    jars = path.parent.glob('*.jar') if path.name == '*' else [path]
    for jar in jars:
      if not jar.is_file() or not zipfile.is_zipfile(jar):
        continue
      with zipfile.ZipFile(jar) as archive:
        for name in ('ModCandidate', 'ModCandidateImpl'):
          if 'net/fabricmc/loader/impl/discovery/' + name + '.class' in archive.namelist():
            found.add(name)
  if len(found) != 1:
    raise ValueError('Classpath must contain one Fabric Loader candidate implementation')
  return found.pop()


class ResolverTest(unittest.TestCase):
  def test_real_resolver_selects_exact_game_variant_and_refuses_incompatible_runtimes(self):
    fixture = CONTRACTS.BundleTest(methodName='runTest')
    fixture.setUp()
    self.addCleanup(fixture.doCleanups)
    if OPTIONS.jar:
      jar = OPTIONS.jar.resolve()
      root = Path(__file__).resolve().parents[2]
      version, targets = CONTRACTS.BUNDLE.configuration(root)
    else:
      fixture.assemble()
      jar = fixture.output
      version, targets = CONTRACTS.BUNDLE.configuration(fixture.root)
    source = fixture.root / 'BundleResolverContract.java'
    source.write_text(SOURCE.replace('ModCandidateImpl',
      candidate_type(OPTIONS.loader_classpath)), encoding='utf-8')
    scenarios = []
    expected_lines = []
    for mc, target in targets.items():
      expected = version + '+mc' + mc
      scenarios.extend([mc, str(target['java']), target['minLoader'], target['minFabricApi'],
        expected, mc])
      expected_lines.append('SELECTED ' + mc + ' ' + expected)
    first_mc, first = next(iter(targets.items()))
    for mc, java, loader, api, label in (
        ('1.18.2', '17', first['minLoader'], first['minFabricApi'], 'unsupported-game'),
        (first_mc, '8', first['minLoader'], first['minFabricApi'], 'old-java'),
        (first_mc, str(first['java']), '0.1.0', first['minFabricApi'], 'old-loader'),
        (first_mc, str(first['java']), first['minLoader'], '0.0.1', 'old-api')):
      scenarios.extend([mc, java, loader, api, 'FAIL', label])
      expected_lines.append('REJECTED ' + label)
    result = subprocess.run([OPTIONS.java, '--class-path', OPTIONS.loader_classpath,
      str(source), str(jar), str(fixture.root), *scenarios],
      encoding='utf-8', errors='backslashreplace', capture_output=True, timeout=60)
    self.assertEqual(result.returncode, 0, result.stdout + '\n' + result.stderr)
    actual = [line for line in result.stdout.splitlines()
      if line.startswith(('SELECTED ', 'REJECTED '))]
    self.assertEqual(actual, expected_lines)


if __name__ == '__main__':
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument('--loader-classpath', required=True)
  parser.add_argument('--java', default='java')
  parser.add_argument('--jar', type=Path)
  OPTIONS, remaining = parser.parse_known_args()
  unittest.main(argv=[__file__, *remaining])
