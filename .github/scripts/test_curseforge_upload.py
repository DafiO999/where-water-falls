"""Tests for curseforge_upload.py: every release jar against a stand-in CurseForge. No token or network needed.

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

# The listed Minecraft versions, out of order, as the list may be. Each has a Fabric and a NeoForge jar; 1.20.1 has a Forge jar.
GAMES = ["26.1", "26.1.2", "26.4", "1.21", "1.21.1", "1.21.11"]
TARGETS = [cf.Target("1.20.1", "forge")] + [cf.Target(game, loader) for game in
           ("1.21", "1.21.1", "1.21.11", "26.1", "26.1.2", "26.4") for loader in ("fabric", "neoforge")]
FORGE, OLD_FABRIC = TARGETS[:2]
NEW_FABRIC, NEW_NEOFORGE = TARGETS[-2:]
LOADER_NAMES = {"fabric": "Fabric", "neoforge": "NeoForge", "forge": "Forge"}
FABRIC_MODULES = ["fabric-biome-api-v1", "fabric-data-attachment-api-v1", "fabric-lifecycle-events-v1"]


def jar_file_name(target, version=VERSION):
    return f"where-water-falls-{version}+mc{target.minecraft}-{target.loader}.jar"


def jar_files(target, version=VERSION, declared=None, skip=()):
    """The files a real jar of this target carries, as {path: text}."""
    declared = declared or target.minecraft
    files = {"data/where_water_falls/worldgen/structure/colossal_falls.json": "{}"}
    for cls in cf.IMPLEMENTATION_CLASSES + [cf.ENTRY_POINTS[target.loader]]:
        files[f"wherewaterfalls/{cls}.class"] = "x"
    if target.loader == "fabric":
        depends = {"fabricloader": ">=0.20.1", "minecraft": f"={declared}", "java": ">=21"}
        depends |= {module: "*" for module in FABRIC_MODULES}
        files["fabric.mod.json"] = json.dumps({"schemaVersion": 1, "id": "where_water_falls", "version": version,
                                               "license": "MIT", "depends": depends})
    else:
        needed = "mandatory=true" if target.loader == "forge" else 'type="required"'
        files[cf.DESCRIPTORS[target.loader]] = f'''modLoader="javafml"
loaderVersion="[1,)"
license="MIT"

[[mods]]
modId="where_water_falls"
version="{version}"

[[dependencies.where_water_falls]]
modId="{target.loader}"
{needed}
versionRange="[1,)"

[[dependencies.where_water_falls]]
modId="minecraft"
{needed}
versionRange="[{declared}]"
'''
    if target.loader == "forge":
        files |= {config: "{}" for config in cf.FORGE_MIXINS}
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
        versions = [("1.20.1", 5)] + [(game, 6) for game in ("1.21", "1.21.1", "1.21.11")]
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
        self.write_versions(GAMES)
        (self.root / cf.FORGE).parent.mkdir(parents=True)
        (self.root / cf.FORGE).write_text("minecraft_version=1.20.1\nforge_version=47.4.29\n")
        self.jars = self.root / cf.JARS
        self.jars.mkdir(parents=True)
        for target in TARGETS:
            self.write_target(target)
        self.fake = None
        os.environ["CURSEFORGE_TOKEN"] = "test-token"
        self.addCleanup(os.environ.pop, "CURSEFORGE_TOKEN", None)

    def write_target(self, target, extra=None, **options):
        write_jar(self.jars / jar_file_name(target), jar_files(target, **options) | (extra or {}))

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


class TargetTest(ReleaseTest):
    def test_targets_from_the_oldest_minecraft_version(self):
        self.assertEqual(cf.release_targets(self.root), TARGETS)

    def test_verify_accepts_every_jar(self):
        output = self.run_script("--verify")
        self.assertIn("13 jars, one for each Minecraft version and loader.", output)
        self.assertIsNone(self.fake, "--verify must not contact CurseForge")

    def test_jars_of_earlier_versions_are_ignored(self):
        write_jar(self.jars / jar_file_name(NEW_FABRIC, "0.6.0"), jar_files(NEW_FABRIC, version="0.6.0"))
        write_jar(self.jars / "where-water-falls-0.6.0+mc26.1-26.4.jar", {})
        self.assertIn("13 jars", self.run_script("--verify"))

    def test_dry_run_shows_every_jar_with_its_name_and_tags(self):
        output = self.run_script("--tag", f"v{VERSION}", "--dry-run")
        for target in TARGETS:
            loader = LOADER_NAMES[target.loader]
            requires = ", requires fabric-api" if target.loader == "fabric" else ""
            self.assertIn(f'{jar_file_name(target)}: "Where Water Falls {VERSION} for {loader} {target.minecraft}", '
                          f"release, {target.minecraft}, {loader}, Client, Server{requires}", output.splitlines())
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
        self.assertEqual([upload["filename"] for upload in self.fake.uploads], [jar_file_name(t) for t in TARGETS])
        bukkit = next(v["id"] for v in self.fake.versions if v["gameVersionTypeID"] == 50)
        for target, upload in zip(TARGETS, self.fake.uploads):
            with self.subTest(target=target):
                metadata, loader = upload["metadata"], LOADER_NAMES[target.loader]
                self.assertEqual(upload["bytes"], (self.jars / upload["filename"]).read_bytes())
                self.assertEqual(metadata["displayName"], f"Where Water Falls {VERSION} for {loader} {target.minecraft}")
                self.assertEqual([self.fake.names[i] for i in metadata["gameVersions"]],
                                 [target.minecraft, loader, "Client", "Server"])
                self.assertNotIn(bukkit, metadata["gameVersions"])
                self.assertEqual(metadata["releaseType"], "release")
                self.assertEqual(metadata["changelog"], "- New falls.\n")
                self.assertEqual(metadata["changelogType"], "markdown")
                if target.loader == "fabric":
                    self.assertEqual(metadata["relations"]["projects"],
                                     [{"slug": "fabric-api", "type": "requiredDependency"}])
                else:
                    self.assertNotIn("relations", metadata)

    def test_from_continues_an_upload_that_stopped(self):
        self.run_script("--tag", f"v{VERSION}", "--project", PROJECT, "--from", jar_file_name(NEW_FABRIC))
        self.assertEqual([upload["filename"] for upload in self.fake.uploads],
                         [jar_file_name(NEW_FABRIC), jar_file_name(NEW_NEOFORGE)])


class FailureTest(ReleaseTest):
    def test_missing_jar(self):
        (self.jars / jar_file_name(OLD_FABRIC)).unlink()
        self.assert_fails(f"Missing {jar_file_name(OLD_FABRIC)}. Build it with ./gradlew -p release releaseJars",
                          "--tag", f"v{VERSION}", "--project", PROJECT)

    def test_missing_forge_jar(self):
        (self.jars / jar_file_name(FORGE)).unlink()
        self.assert_fails(f"Missing {jar_file_name(FORGE)}. Build it with ./gradlew -p release/forge-1.20.1 releaseJar",
                          "--verify")

    def test_unexpected_jar(self):
        for name in (f"where-water-falls-{VERSION}+mc1.19.2-forge.jar", f"where-water-falls-{VERSION}+mc26.1-26.4.jar"):
            with self.subTest(name=name):
                write_jar(self.jars / name, {})
                self.assert_fails(f"Unexpected {name}", "--verify")

    def test_jar_for_another_minecraft_version(self):
        for target, found in ((FORGE, "[1.0]"), (NEW_FABRIC, "=1.0"), (NEW_NEOFORGE, "[1.0]")):
            with self.subTest(target=target):
                self.write_target(target, declared="1.0")
                self.assert_fails(f"{LOADER_NAMES[target.loader]} declares Minecraft {found}, not ", "--verify")

    def test_jar_with_another_mod_version(self):
        for target in (FORGE, NEW_FABRIC, NEW_NEOFORGE):
            with self.subTest(target=target):
                self.write_target(target, version="0.6.0")
                self.assert_fails(f"{LOADER_NAMES[target.loader]} mod version is 0.6.0, not {VERSION}", "--verify")

    def test_jar_without_a_needed_file(self):
        for target, name, message in (
                (FORGE, "where_water_falls.refmap.json", "has no where_water_falls.refmap.json"),
                (FORGE, "wherewaterfalls/ForgeWaterfalls.class", "has no Forge build of ForgeWaterfalls"),
                (NEW_NEOFORGE, "META-INF/neoforge.mods.toml", "has no META-INF/neoforge.mods.toml"),
                (NEW_NEOFORGE, "wherewaterfalls/NeoForgeWaterfalls.class", "has no NeoForge build of NeoForgeWaterfalls"),
                (NEW_FABRIC, "fabric.mod.json", "has no fabric.mod.json"),
                (NEW_FABRIC, "wherewaterfalls/WhereWaterFalls.class", "has no Fabric build of WhereWaterFalls"),
                (OLD_FABRIC, "data/where_water_falls/worldgen/structure/colossal_falls.json",
                 "has no colossal falls structure")):
            with self.subTest(target=target, name=name):
                self.write_target(target, skip={name})
                self.assert_fails(message, "--verify")
                self.write_target(target)

    def test_jar_with_another_loaders_descriptor(self):
        for target, name in ((FORGE, "fabric.mod.json"), (NEW_FABRIC, "META-INF/neoforge.mods.toml"),
                             (NEW_NEOFORGE, "META-INF/mods.toml")):
            with self.subTest(target=target):
                self.write_target(target, extra={name: "{}"})
                self.assert_fails(f"has {name}, which the {LOADER_NAMES[target.loader]} jar must not carry", "--verify")

    def test_damaged_jar(self):
        (self.jars / jar_file_name(OLD_FABRIC)).write_bytes(b"not a zip")
        self.assert_fails(f"{jar_file_name(OLD_FABRIC)}: not a valid jar", "--verify")

    def test_required_mod_without_curseforge_project(self):
        metadata = json.loads(jar_files(NEW_FABRIC)["fabric.mod.json"])
        metadata["depends"]["cloth-config"] = "*"
        self.write_target(NEW_FABRIC, extra={"fabric.mod.json": json.dumps(metadata)})
        self.assert_fails("requires cloth-config, which has no CurseForge project", "--verify")

    def test_from_a_jar_the_release_does_not_have(self):
        self.assert_fails("--from other.jar: this release has no such jar", "--tag", f"v{VERSION}", "--project", PROJECT,
                          "--from", "other.jar")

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
        self.assertIn(f"Continue with --from {jar_file_name(OLD_FABRIC)}", str(caught.exception))
        left = str(caught.exception).split("Not uploaded: ")[1].split(", ")
        self.assertEqual(left, [jar_file_name(target) for target in TARGETS[1:]])


class RepositoryTest(unittest.TestCase):
    def test_every_listed_minecraft_version_belongs_to_a_ci_build(self):
        settings = (REPO / "release" / "settings.gradle").read_text()
        workflow = (REPO / ".github" / "workflows" / "build.yml").read_text()
        self.assertIn("it == '1.21' || it.startsWith('1.21.') : it.startsWith('26.')", settings)
        self.assertEqual(re.findall(r"series: '(\d+)'", workflow), ["121", "26"])
        for minecraft in cf.read_properties(REPO / cf.VERSIONS):
            self.assertRegex(minecraft, r"^(1\.21(\.\d+)?|26(\.\d+)+)$")

    def test_jar_names_match_the_gradle_builds(self):
        build = (REPO / "release" / "build.gradle").read_text()
        self.assertIn('rename { "where-water-falls-${project.version}+mc${minecraftVersion}-${loader}.jar" }', build)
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
