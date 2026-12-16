"""Tests for curseforge_upload.py: both family jars and the Forge jar against a stand-in CurseForge. No token or network needed.

Run from the repository root: python3 -m unittest discover -s .github/scripts -p 'test_*.py'
"""
import json
import os
import re
import shutil
import tempfile
import unittest
import zipfile
from email.parser import BytesParser
from email.policy import HTTP
from pathlib import Path

import curseforge_upload as cf

REPO = Path(__file__).resolve().parents[2]
VERSION = "0.7.0"
PROJECT = "1234567"
CHANGELOG = f"# {VERSION} — New falls\n\n- New falls.\n\n# 0.6.0 — Older\n\n- Older notes.\n"

# One jar per Minecraft family, each covering every version of its family on both loaders, and one Forge jar.
FAMILIES = {
    "1.21.x": ["1.21", "1.21.1", "1.21.11"],
    "26.x": ["26.1", "26.1.2", "26.4"],
    "forge": ["1.20.1"],
}
SPANS = {"1.21.x": "Fabric and NeoForge 1.21–1.21.11", "26.x": "Fabric and NeoForge 26.1–26.4",
         "forge": "Forge 1.20.1"}
LOADER_TAGS = {"1.21.x": ["Fabric", "NeoForge"], "26.x": ["Fabric", "NeoForge"], "forge": ["Forge"]}
FABRIC_MODULES = ["fabric-biome-api-v1", "fabric-data-attachment-api-v1", "fabric-lifecycle-events-v1"]


def jar_file_name(family, version=VERSION):
    games = FAMILIES[family]
    if family == "forge":
        return f"where-water-falls-{version}+mc{games[0]}-forge.jar"
    return f"where-water-falls-{version}+mc{games[0]}-{games[-1]}.jar"


def forge_jar_files(version=VERSION, declared=None, skip=()):
    """The files the real Forge jar carries, as {path: text}."""
    declared = declared or FAMILIES["forge"]
    files = {"META-INF/mods.toml": f'''modLoader="javafml"
loaderVersion="[47,)"
license="MIT"

[[mods]]
modId="where_water_falls"
version="{version}"

[[dependencies.where_water_falls]]
modId="forge"
mandatory=true
versionRange="[47,)"

[[dependencies.where_water_falls]]
modId="minecraft"
mandatory=true
versionRange="{",".join(f"[{game}]" for game in declared)}"
'''}
    files["data/where_water_falls/worldgen/structure/colossal_falls.json"] = "{}"
    for cls in cf.IMPLEMENTATION_CLASSES + [cf.ENTRY_POINTS["forge"]]:
        files[f"wherewaterfalls/{cls}.class"] = "x"
    for config in cf.FORGE_MIXINS:
        files[config] = "{}"
    return {name: text for name, text in files.items() if name not in skip}


def jar_files(family, version=VERSION, declared=None, neoforge_declared=None, skip=()):
    """The files a real family jar carries, as {path: text}."""
    if family == "forge":
        return forge_jar_files(version, declared, skip)
    games = FAMILIES[family]
    declared = declared or games
    neoforge_declared = neoforge_declared or declared
    depends = {"fabricloader": ">=0.20.1", "minecraft": [f"={game}" for game in declared], "java": ">=21"}
    depends |= {module: "*" for module in FABRIC_MODULES}
    files = {"fabric.mod.json": json.dumps({"schemaVersion": 1, "id": "where_water_falls", "version": version,
                                            "license": "MIT", "depends": depends})}
    files["META-INF/neoforge.mods.toml"] = f'''modLoader="javafml"
loaderVersion="[1,)"
license="MIT"

[[mods]]
modId="where_water_falls"
version="{version}"

[[dependencies.where_water_falls]]
modId="neoforge"
type="required"
versionRange="[21.1,)"

[[dependencies.where_water_falls]]
modId="minecraft"
type="required"
versionRange="{",".join(f"[{game}]" for game in neoforge_declared)}"
'''
    files["data/where_water_falls/worldgen/structure/colossal_falls.json"] = "{}"
    for bootstrap in cf.BOOTSTRAP_CLASSES:
        files[f"wherewaterfalls/bundle/{bootstrap}.class"] = "x"
    for loader, _ in cf.LOADERS:
        for game in games:
            for cls in cf.IMPLEMENTATION_CLASSES + [cf.ENTRY_POINTS[loader]]:
                files[f"{cf.implementation_package(loader, game)}/{cls}.class"] = "x"
    return {name: text for name, text in files.items() if name not in skip}


def write_jar(path, files):
    with zipfile.ZipFile(path, "w") as archive:
        for name, text in files.items():
            archive.writestr(name, text)


class FakeCurseForge:
    """Answers like CurseForge's upload API and records every upload."""

    TYPES = [{"id": 5, "slug": "minecraft-1-20"}, {"id": 6, "slug": "minecraft-1-21"},
             {"id": 7, "slug": "minecraft-26-1"}, {"id": 8, "slug": "minecraft-26-4"}, {"id": 50, "slug": "bukkit"},
             {"id": 68441, "slug": "modloader"}, {"id": 75208, "slug": "environment"}]

    def __init__(self, token, missing=(), fail_on_upload=None):
        self.token = token
        self.uploads = []
        self.fail_on_upload = fail_on_upload
        versions = [("1.20.1", 5)] + [(game, 6) for game in FAMILIES["1.21.x"]]
        versions += [("26.1", 7), ("26.1.2", 7), ("26.4", 8)]
        versions += [("1.21.1", 50)]  # the same name under another game version type
        versions += [(name, 68441) for name in ("Forge", "Fabric", "NeoForge", "Quilt")]
        versions += [(name, 75208) for name in ("Client", "Server")]
        self.versions = [{"id": 1000 + index, "gameVersionTypeID": type_id, "name": name}
                         for index, (name, type_id) in enumerate(versions) if name not in missing]
        self.names = {v["id"]: v["name"] for v in self.versions}

    def call(self, path, data=None, content_type=None):
        if path == "/game/versions":
            return self.versions
        if path == "/game/version-types":
            return self.TYPES
        assert path == f"/projects/{PROJECT}/upload-file", path
        if self.fail_on_upload is not None and len(self.uploads) == self.fail_on_upload:
            raise cf.ReleaseError(f"CurseForge answered 500 for {path}: down")
        message = BytesParser(policy=HTTP).parsebytes(
            f"Content-Type: {content_type}\r\n\r\n".encode() + data)
        parts = {part.get_param("name", header="content-disposition"): part for part in message.iter_parts()}
        file_part = parts["file"]
        self.uploads.append({"metadata": json.loads(parts["metadata"].get_content()),
                             "filename": file_part.get_filename(),
                             "bytes": file_part.get_payload(decode=True)})
        return {"id": 9000 + len(self.uploads)}


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        (self.root / "gradle.properties").write_text(f"minecraft_version=26.3\nmod_version={VERSION}\n")
        (self.root / "CHANGELOG.md").write_text(CHANGELOG)
        self.write_versions(FAMILIES["1.21.x"] + FAMILIES["26.x"])
        (self.root / cf.FORGE).parent.mkdir(parents=True)
        (self.root / cf.FORGE).write_text("minecraft_version=1.20.1\nforge_version=47.4.29\n")
        self.jars = self.root / cf.JARS
        self.jars.mkdir(parents=True)
        for family in FAMILIES:
            write_jar(self.jars / jar_file_name(family), jar_files(family))
        self.fake = None
        os.environ["CURSEFORGE_TOKEN"] = "test-token"
        self.addCleanup(os.environ.pop, "CURSEFORGE_TOKEN", None)

    def write_versions(self, games):
        (self.root / cf.VERSIONS).parent.mkdir(parents=True, exist_ok=True)
        lines = ["# Minecraft release = Fabric API build, NeoForge build"]
        lines += [f"{game}=0.1.0+{game},1.0.0" for game in games]
        (self.root / cf.VERSIONS).write_text("\n".join(lines) + "\n")

    def run_script(self, *args, **fake_options):
        lines = []

        def connect(token):
            self.fake = FakeCurseForge(token, **fake_options)
            return self.fake

        cf.run(list(args), root=self.root, connect=connect, out=lines.append)
        return "\n".join(lines)

    def assert_fails(self, message, *args, **fake_options):
        with self.assertRaises(cf.ReleaseError) as caught:
            self.run_script(*args, **fake_options)
        self.assertIn(message, str(caught.exception))
        if self.fake:
            self.assertEqual(self.fake.uploads, [], "nothing may be uploaded after a failed check")
        return str(caught.exception)


class FamilyTest(ReleaseTest):
    def test_families_in_release_order(self):
        families = cf.release_families(self.root)
        self.assertEqual([f.name for f in families], ["1.21.x", "26.x", "forge"])
        self.assertEqual(families[0].minecraft, ("1.21", "1.21.1", "1.21.11"))
        self.assertEqual(families[1].minecraft, ("26.1", "26.1.2", "26.4"))
        self.assertEqual(families[2].minecraft, ("1.20.1",))
        self.assertEqual(families[2].loaders, (cf.FORGE_LOADER,))

    def test_verify_accepts_both_jars(self):
        output = self.run_script("--verify")
        self.assertIn("3 jars: one per Minecraft family and one for Forge.", output)
        self.assertIsNone(self.fake, "--verify must not contact CurseForge")

    def test_jars_of_earlier_versions_are_ignored(self):
        write_jar(self.jars / jar_file_name("26.x", "0.6.0"), jar_files("26.x", version="0.6.0"))
        write_jar(self.jars / jar_file_name("forge", "0.6.0"), jar_files("forge", version="0.6.0"))
        self.assertIn("3 jars", self.run_script("--verify"))

    def test_dry_run_shows_every_jar_with_its_name_and_tags(self):
        output = self.run_script("--tag", f"v{VERSION}", "--dry-run")
        for family, games in FAMILIES.items():
            line = next(line for line in output.splitlines() if line.startswith(jar_file_name(family)))
            self.assertIn(f'"Where Water Falls {VERSION} for {SPANS[family]}"', line)
            requires = "" if family == "forge" else ", requires fabric-api"
            self.assertTrue(line.endswith(", ".join(games + LOADER_TAGS[family]) + ", Client, Server" + requires), line)
        self.assertIn("- New falls.", output)
        self.assertNotIn("Older notes", output)
        self.assertIsNone(self.fake, "--dry-run must not contact CurseForge")

    def test_check_resolves_every_tag_and_uploads_nothing(self):
        output = self.run_script("--tag", f"v{VERSION}", "--check", "--notes-out", str(self.root / "notes.md"))
        self.assertIn("All CurseForge tags found.", output)
        self.assertEqual(self.fake.uploads, [])
        self.assertEqual((self.root / "notes.md").read_text(), "- New falls.\n")

    def test_upload_publishes_each_jar_once_with_its_own_metadata(self):
        self.run_script("--tag", f"v{VERSION}", "--project", PROJECT)
        uploads = {upload["filename"]: upload for upload in self.fake.uploads}
        self.assertEqual(set(uploads), {jar_file_name(family) for family in FAMILIES})
        bukkit = next(v["id"] for v in self.fake.versions if v["gameVersionTypeID"] == 50)
        for family, games in FAMILIES.items():
            with self.subTest(family=family):
                upload = uploads[jar_file_name(family)]
                metadata = upload["metadata"]
                self.assertEqual(upload["bytes"], (self.jars / upload["filename"]).read_bytes())
                self.assertEqual(metadata["displayName"], f"Where Water Falls {VERSION} for {SPANS[family]}")
                self.assertEqual(sorted(self.fake.names[i] for i in metadata["gameVersions"]),
                                 sorted(games + LOADER_TAGS[family] + ["Client", "Server"]))
                self.assertNotIn(bukkit, metadata["gameVersions"])
                self.assertEqual(metadata["releaseType"], "release")
                self.assertEqual(metadata["changelog"], "- New falls.\n")
                self.assertEqual(metadata["changelogType"], "markdown")
                if family == "forge":
                    self.assertNotIn("relations", metadata)
                else:
                    self.assertEqual(metadata["relations"]["projects"],
                                     [{"slug": "fabric-api", "type": "requiredDependency"}])


class FailureTest(ReleaseTest):
    def test_missing_jar(self):
        (self.jars / jar_file_name("1.21.x")).unlink()
        self.assert_fails(f"Missing {jar_file_name('1.21.x')}", "--tag", f"v{VERSION}", "--project", PROJECT)

    def test_unexpected_jar(self):
        write_jar(self.jars / f"where-water-falls-{VERSION}+mc1.19.2-forge.jar", jar_files("forge"))
        self.assert_fails(f"Unexpected where-water-falls-{VERSION}+mc1.19.2-forge.jar", "--verify")

    def test_missing_forge_jar(self):
        (self.jars / jar_file_name("forge")).unlink()
        self.assert_fails(f"Missing {jar_file_name('forge')}. Build it with ./gradlew -p release/forge-1.20.1 releaseJar",
                          "--verify")

    def test_forge_jar_for_another_minecraft_version(self):
        write_jar(self.jars / jar_file_name("forge"), jar_files("forge", declared=["1.20.2"]))
        self.assert_fails("Forge declares Minecraft [1.20.2], not [1.20.1]", "--verify")

    def test_forge_jar_with_another_mod_version(self):
        write_jar(self.jars / jar_file_name("forge"), jar_files("forge", version="0.6.0"))
        self.assert_fails(f"Forge mod version is 0.6.0, not {VERSION}", "--verify")

    def test_forge_jar_without_mixins(self):
        write_jar(self.jars / jar_file_name("forge"), jar_files("forge", skip={"where_water_falls.refmap.json"}))
        self.assert_fails("has no where_water_falls.refmap.json", "--verify")

    def test_forge_jar_without_entry_point(self):
        write_jar(self.jars / jar_file_name("forge"), jar_files("forge", skip={"wherewaterfalls/ForgeWaterfalls.class"}))
        self.assert_fails("has no Forge build of ForgeWaterfalls", "--verify")

    def test_forge_jar_with_another_loaders_descriptor(self):
        write_jar(self.jars / jar_file_name("forge"), jar_files("forge") | {"fabric.mod.json": "{}"})
        self.assert_fails("has fabric.mod.json, which the Forge jar must not carry", "--verify")

    def test_minecraft_version_outside_every_family(self):
        self.write_versions(["1.19.2"])
        self.assert_fails("Minecraft 1.19.2 belongs to no family", "--verify")

    def test_fabric_declares_other_minecraft_versions(self):
        write_jar(self.jars / jar_file_name("26.x"), jar_files("26.x", declared=["26.1", "26.1.2"],
                                                               neoforge_declared=FAMILIES["26.x"]))
        self.assert_fails("Fabric declares Minecraft ['=26.1', '=26.1.2'], not ['=26.1', '=26.1.2', '=26.4']",
                          "--verify")

    def test_neoforge_declares_other_minecraft_versions(self):
        write_jar(self.jars / jar_file_name("26.x"), jar_files("26.x", neoforge_declared=["26.1"]))
        self.assert_fails("NeoForge declares Minecraft [26.1], not [26.1],[26.1.2],[26.4]", "--verify")

    def test_jar_with_another_mod_version(self):
        write_jar(self.jars / jar_file_name("1.21.x"), jar_files("1.21.x", version="0.6.0"))
        self.assert_fails(f"Fabric mod version is 0.6.0, not {VERSION}", "--verify")

    def test_missing_loader_descriptor(self):
        write_jar(self.jars / jar_file_name("26.x"), jar_files("26.x", skip={"META-INF/neoforge.mods.toml"}))
        self.assert_fails("has no META-INF/neoforge.mods.toml", "--verify")

    def test_forge_descriptor(self):
        write_jar(self.jars / jar_file_name("26.x"), jar_files("26.x") | {"META-INF/mods.toml": ""})
        self.assert_fails("has META-INF/mods.toml", "--verify")

    def test_missing_version_build(self):
        write_jar(self.jars / jar_file_name("26.x"),
                  jar_files("26.x", skip={"wherewaterfalls/variant/neoforge/v26_4/WhereWaterFalls.class"}))
        self.assert_fails("has no neoforge 26.4 build of WhereWaterFalls", "--verify")

    def test_missing_entry_point(self):
        write_jar(self.jars / jar_file_name("1.21.x"),
                  jar_files("1.21.x", skip={"wherewaterfalls/variant/fabric/v1_21_11/FabricWaterfalls.class"}))
        self.assert_fails("has no fabric 1.21.11 build of FabricWaterfalls", "--verify")

    def test_missing_bootstrap(self):
        write_jar(self.jars / jar_file_name("26.x"),
                  jar_files("26.x", skip={"wherewaterfalls/bundle/Variant.class"}))
        self.assert_fails("has no Variant bootstrap", "--verify")

    def test_missing_world_generation_data(self):
        write_jar(self.jars / jar_file_name("26.x"),
                  jar_files("26.x", skip={"data/where_water_falls/worldgen/structure/colossal_falls.json"}))
        self.assert_fails("has no colossal falls structure", "--verify")

    def test_damaged_jar(self):
        (self.jars / jar_file_name("1.21.x")).write_bytes(b"not a zip")
        self.assert_fails(f"{jar_file_name('1.21.x')}: not a valid jar", "--verify")

    def test_required_mod_without_curseforge_project(self):
        files = jar_files("26.x")
        metadata = json.loads(files["fabric.mod.json"])
        metadata["depends"]["cloth-config"] = "*"
        write_jar(self.jars / jar_file_name("26.x"), files | {"fabric.mod.json": json.dumps(metadata)})
        self.assert_fails("requires cloth-config, which has no CurseForge project", "--verify")

    def test_tag_that_is_not_mod_version(self):
        self.assert_fails(f"Tag v0.7.1 does not match mod_version {VERSION}", "--tag", "v0.7.1", "--project", PROJECT)

    def test_missing_changelog_section(self):
        (self.root / "CHANGELOG.md").write_text("# 0.6.0\n\n- Older notes.\n")
        self.assert_fails(f"CHANGELOG.md has no section '# {VERSION}'", "--tag", f"v{VERSION}", "--project", PROJECT)

    def test_changelog_heading_must_name_the_exact_version(self):
        (self.root / "CHANGELOG.md").write_text(f"# {VERSION}.1\n\n- Other notes.\n")
        self.assert_fails(f"CHANGELOG.md has no section '# {VERSION}'", "--tag", f"v{VERSION}", "--dry-run")

    def test_unknown_curseforge_tags_stop_every_upload(self):
        message = self.assert_fails("CurseForge tags that can't be used", "--tag", f"v{VERSION}", "--project",
                                    PROJECT, missing=("26.4", "NeoForge"))
        self.assertIn("26.4 (minecraft): no such tag", message)
        self.assertIn("NeoForge (loader): no such tag", message)

    def test_missing_token(self):
        os.environ.pop("CURSEFORGE_TOKEN")
        self.assert_fails("CURSEFORGE_TOKEN is not set", "--tag", f"v{VERSION}", "--check")

    def test_missing_project(self):
        self.assert_fails("--project is required to upload", "--tag", f"v{VERSION}", "--project", "")

    def test_failed_upload_names_the_jars_left(self):
        with self.assertRaises(cf.ReleaseError) as caught:
            self.run_script("--tag", f"v{VERSION}", "--project", PROJECT, fail_on_upload=1)
        self.assertEqual(len(self.fake.uploads), 1)
        left = str(caught.exception).split("Not uploaded: ")[1].split(", ")
        self.assertEqual(left, [jar_file_name("26.x"), jar_file_name("forge")])


class RepositoryTest(unittest.TestCase):
    def test_every_listed_minecraft_version_has_a_family(self):
        families = cf.release_families(REPO)
        self.assertEqual([family.name for family in families], ["1.21.x", "26.x", "forge"])

    def test_jar_names_match_the_gradle_builds(self):
        build = (REPO / "release" / "build.gradle").read_text()
        self.assertIn('"../build/releases/where-water-falls-${rootProject.version}+mc${label}.jar"', build)
        self.assertIn('def label = "${expected.first()}-${expected.last()}"', build)
        forge = (REPO / "release" / "forge-1.20.1" / "build.gradle").read_text()
        self.assertIn('rename { "where-water-falls-${project.version}+mc${minecraft_version}-forge.jar" }', forge)

    def test_mod_id_matches_the_mod(self):
        metadata = json.loads((REPO / "src" / "main" / "resources" / "fabric.mod.json").read_text())
        self.assertEqual(metadata["id"], cf.MOD_ID)
        self.assertEqual(metadata["name"], cf.MOD_NAME)

    def test_changelog_has_the_current_version(self):
        version = cf.read_properties(REPO / "gradle.properties")["mod_version"]
        self.assertTrue(cf.changelog_section(REPO, version).strip())

    def test_workflow_pins_actions_and_keeps_the_token_in_the_publish_job(self):
        workflow = (REPO / ".github" / "workflows" / "build.yml").read_text()
        for action in re.findall(r"uses:\s*(\S+)", workflow):
            self.assertRegex(action, r"@[0-9a-f]{40}$", f"{action} is not pinned to a commit")
        build, publish = workflow.split("\n  publish:\n")
        self.assertNotIn("secrets.", build)
        self.assertIn("contents: read", build)
        self.assertIn("environment: release", publish)
        self.assertIn("contents: write", publish)


if __name__ == "__main__":
    unittest.main()
