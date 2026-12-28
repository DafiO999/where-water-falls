#!/usr/bin/env python3
"""Checks the release jars and uploads them to CurseForge.

Every release has one jar per Minecraft family (1.21.x and 26.x) and one Forge jar. Each family jar covers every
Minecraft version of its family listed in release/gradle/minecraft.properties and loads on both Fabric and NeoForge. The
Forge jar covers the one Minecraft version in release/forge-1.20.1/gradle.properties. Each jar becomes one CurseForge
file with a display name, all its Minecraft versions, its loaders, Client and Server, the mods it requires, and this
version's section of CHANGELOG.md as its changelog. Before anything is uploaded, every jar is opened to confirm it
declares the mod version and exactly its Minecraft versions, and that it holds a build of the mod for each of them on
each of its loaders.

Usage:
  curseforge_upload.py --verify                        check that the folder holds the right jars; no tag needed
  curseforge_upload.py --tag vX.Y.Z --dry-run          also show what would be uploaded; no token or network needed
  curseforge_upload.py --tag vX.Y.Z --check            also resolve every tag on CurseForge; uploads nothing
  curseforge_upload.py --tag vX.Y.Z --project <id>     upload
Options:
  --jars <folder>      the release jars (default build/releases)
  --notes-out <file>   write this version's changelog section to <file> (used for the GitHub release text)
The API token is read from the CURSEFORGE_TOKEN environment variable.
"""
import argparse
import json
import os
import re
import sys
import tomllib
import urllib.error
import urllib.request
import uuid
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

API = "https://minecraft.curseforge.com/api"
USER_AGENT = "where-water-falls-release"
ROOT = Path(__file__).resolve().parents[2]
VERSIONS = Path("release/gradle/minecraft.properties")
FORGE = Path("release/forge-1.20.1/gradle.properties")
JARS = Path("build/releases")
ENVIRONMENT_TAGS = ["Client", "Server"]

MOD_ID = "where_water_falls"
MOD_NAME = "Where Water Falls"
FILE_PREFIX = "where-water-falls"

# Every family jar loads on both loaders: (id in the jar's packages, CurseForge tag).
LOADERS = [("fabric", "Fabric"), ("neoforge", "NeoForge")]
FORGE_LOADER = ("forge", "Forge")
FABRIC_DESCRIPTOR = "fabric.mod.json"
NEOFORGE_DESCRIPTOR = "META-INF/neoforge.mods.toml"
FORGE_DESCRIPTOR = "META-INF/mods.toml"
DESCRIPTORS = {FABRIC_DESCRIPTOR, NEOFORGE_DESCRIPTOR, FORGE_DESCRIPTOR}

# Required dependencies that come with the platform and need no CurseForge relation.
PLATFORM_DEPENDENCIES = {"minecraft", "java", "neoforge", "forge", "fabricloader"}
# Other mods a jar may require, by mod id, with the CurseForge project to mark as a required dependency.
DEPENDENCY_PROJECTS = {
    "fabric-api": "fabric-api",
    "fabric-biome-api-v1": "fabric-api",
    "fabric-data-attachment-api-v1": "fabric-api",
    "fabric-lifecycle-events-v1": "fabric-api",
    "fabric-networking-api-v1": "fabric-api",
    "fabric-screen-api-v1": "fabric-api",
}

# Classes every loader's build of every Minecraft version must contain, besides its entry point.
IMPLEMENTATION_CLASSES = ["WhereWaterFalls", "WatercourseFeature", "UndergroundFeature"]
ENTRY_POINTS = {"fabric": "FabricWaterfalls", "neoforge": "NeoForgeWaterfalls", "forge": "ForgeWaterfalls"}
FORGE_MIXINS = ["where_water_falls.mixins.json", "where_water_falls.refmap.json"]
BOOTSTRAP_CLASSES = ["FabricBundle", "NeoForgeBundle", "Variant"]


class ReleaseError(Exception):
    """A problem that must stop the release before anything (else) is published."""


@dataclass(frozen=True)
class Family:
    name: str            # 1.21.x, 26.x or forge
    minecraft: tuple     # every Minecraft version the jar declares, oldest first
    loaders: tuple = tuple(LOADERS)  # (id, CurseForge tag) of every loader the jar runs on

    @property
    def forge(self):
        return self.loaders == (FORGE_LOADER,)


@dataclass
class Upload:
    family: Family
    jar: Path
    display_name: str
    tags: list  # (name, kind) pairs; kind is minecraft, loader or environment
    required_projects: list = field(default_factory=list)


def read_properties(path):
    properties = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            properties[key.strip()] = value.strip()
    return properties


def version_key(version):
    return [int(part) if part.isdigit() else part for part in re.split(r"[.\-]", version)]


def family_of(minecraft):
    if re.fullmatch(r"1\.21(\.\d+)?", minecraft):
        return "1.21.x"
    if re.fullmatch(r"26(\.\d+)+", minecraft):
        return "26.x"
    raise ReleaseError(f"{VERSIONS}: Minecraft {minecraft} belongs to no family. Add its family before releasing it.")


def release_families(root):
    """The families in release/gradle/minecraft.properties, each with its Minecraft versions, oldest first, then the
    Forge jar."""
    versions = read_properties(root / VERSIONS)
    if not versions:
        raise ReleaseError(f"{VERSIONS} lists no Minecraft versions.")
    families = {}
    for minecraft in versions:
        families.setdefault(family_of(minecraft), []).append(minecraft)
    result = [Family(name, tuple(sorted(games, key=version_key)))
              for name, games in sorted(families.items(), key=lambda item: version_key(min(item[1], key=version_key)))]
    forge = read_properties(root / FORGE).get("minecraft_version")
    if not forge:
        raise ReleaseError(f"{FORGE} has no minecraft_version.")
    return result + [Family("forge", (forge,), (FORGE_LOADER,))]


def jar_name(version, family):
    if family.forge:
        return f"{FILE_PREFIX}-{version}+mc{family.minecraft[0]}-forge.jar"
    first, last = family.minecraft[0], family.minecraft[-1]
    return f"{FILE_PREFIX}-{version}+mc{first}-{last}.jar"


def version_span(family):
    first, last = family.minecraft[0], family.minecraft[-1]
    return first if first == last else f"{first}–{last}"


def display_name(version, family):
    loaders = " and ".join(tag for _, tag in family.loaders)
    return f"{MOD_NAME} {version} for {loaders} {version_span(family)}"


def release_type(version):
    lower = version.lower()
    return "alpha" if "alpha" in lower else "beta" if "beta" in lower or "rc" in lower else "release"


def changelog_section(root, version):
    """The text under '# X.Y.Z' (optionally followed by ' — title') up to the next version heading."""
    heading = re.compile(rf"# {re.escape(version)}(\s+[—–-]\s+.*)?")
    section, inside = [], False
    for line in (root / "CHANGELOG.md").read_text(encoding="utf-8").splitlines():
        if line.startswith("# "):
            if inside:
                break
            inside = heading.fullmatch(line.strip()) is not None
            continue
        if inside:
            section.append(line)
    text = "\n".join(section).strip()
    if not text:
        raise ReleaseError(f"CHANGELOG.md has no section '# {version}'.")
    return text + "\n"


def implementation_package(loader, minecraft):
    return f"wherewaterfalls/variant/{loader}/v{minecraft.replace('.', '_')}"


def required_projects(jar, required):
    unknown = sorted(required - PLATFORM_DEPENDENCIES - set(DEPENDENCY_PROJECTS))
    if unknown:
        raise ReleaseError(f"{jar.name}: requires {', '.join(unknown)}, which has no CurseForge project in "
                           "DEPENDENCY_PROJECTS")
    return sorted({DEPENDENCY_PROJECTS[mod] for mod in required if mod in DEPENDENCY_PROJECTS})


def toml_requirements(metadata, descriptor, version, family, require):
    """Checks a Forge or NeoForge mods.toml and returns the mod ids it requires."""
    mods = [mod for mod in metadata.get("mods", []) if mod.get("modId") == MOD_ID]
    require(len(mods) == 1, f"{descriptor} does not describe the mod {MOD_ID} exactly once")
    loader = "Forge" if family.forge else "NeoForge"
    require(mods[0].get("version") == version, f"{loader} mod version is {mods[0].get('version')}, not {version}")
    dependencies = {entry["modId"]: entry for entry in metadata.get("dependencies", {}).get(MOD_ID, [])}
    minecraft_range = dependencies.get("minecraft", {}).get("versionRange")
    expected_range = ",".join(f"[{minecraft}]" for minecraft in family.minecraft)
    require(minecraft_range == expected_range, f"{loader} declares Minecraft {minecraft_range}, not {expected_range}")
    return {mod for mod, entry in dependencies.items()
            if entry.get("type", "required" if entry.get("mandatory", True) else "optional") == "required"}


def inspect_forge_jar(jar, family, version):
    """Confirms the jar is the Forge build for exactly its Minecraft version and returns the projects it requires."""
    def require(condition, message):
        if not condition:
            raise ReleaseError(f"{jar.name}: {message}")

    try:
        archive = zipfile.ZipFile(jar)
    except zipfile.BadZipFile:
        raise ReleaseError(f"{jar.name}: not a valid jar")
    with archive:
        require(archive.testzip() is None, "damaged archive")
        names = set(archive.namelist())
        require(FORGE_DESCRIPTOR in names, f"has no {FORGE_DESCRIPTOR}")
        stray = sorted((DESCRIPTORS - {FORGE_DESCRIPTOR}) & names)
        require(not stray, f"has {', '.join(stray)}, which the Forge jar must not carry")
        for cls in IMPLEMENTATION_CLASSES + [ENTRY_POINTS["forge"]]:
            require(f"wherewaterfalls/{cls}.class" in names, f"has no Forge build of {cls}")
        for config in FORGE_MIXINS:
            require(config in names, f"has no {config}")
        require(f"data/{MOD_ID}/worldgen/structure/colossal_falls.json" in names, "has no colossal falls structure")
        forge = tomllib.loads(archive.read(FORGE_DESCRIPTOR).decode("utf-8"))
    return required_projects(jar, toml_requirements(forge, FORGE_DESCRIPTOR, version, family, require))


def inspect_jar(jar, family, version):
    """Confirms the jar is for exactly this family on its loaders and returns the CurseForge projects it requires."""
    if family.forge:
        return inspect_forge_jar(jar, family, version)

    def require(condition, message):
        if not condition:
            raise ReleaseError(f"{jar.name}: {message}")

    try:
        archive = zipfile.ZipFile(jar)
    except zipfile.BadZipFile:
        raise ReleaseError(f"{jar.name}: not a valid jar")
    with archive:
        require(archive.testzip() is None, "damaged archive")
        names = set(archive.namelist())
        for descriptor in (FABRIC_DESCRIPTOR, NEOFORGE_DESCRIPTOR):
            require(descriptor in names, f"has no {descriptor}")
        stray = sorted((DESCRIPTORS - {FABRIC_DESCRIPTOR, NEOFORGE_DESCRIPTOR}) & names)
        require(not stray, f"has {', '.join(stray)}, which belongs to no supported loader")
        fabric = json.loads(archive.read(FABRIC_DESCRIPTOR).decode("utf-8"))
        neoforge = tomllib.loads(archive.read(NEOFORGE_DESCRIPTOR).decode("utf-8"))

        for bootstrap in BOOTSTRAP_CLASSES:
            require(f"wherewaterfalls/bundle/{bootstrap}.class" in names, f"has no {bootstrap} bootstrap")
        for loader, _ in LOADERS:
            for minecraft in family.minecraft:
                package = implementation_package(loader, minecraft)
                for cls in IMPLEMENTATION_CLASSES + [ENTRY_POINTS[loader]]:
                    require(f"{package}/{cls}.class" in names, f"has no {loader} {minecraft} build of {cls}")
        require(f"data/{MOD_ID}/worldgen/structure/colossal_falls.json" in names, "has no colossal falls structure")

    require(fabric.get("id") == MOD_ID, f"Fabric mod id is {fabric.get('id')}, not {MOD_ID}")
    require(fabric.get("version") == version, f"Fabric mod version is {fabric.get('version')}, not {version}")
    depends = fabric.get("depends", {})
    expected_fabric = [f"={minecraft}" for minecraft in family.minecraft]
    require(depends.get("minecraft") == expected_fabric,
            f"Fabric declares Minecraft {depends.get('minecraft')}, not {expected_fabric}")

    required = set(depends) | toml_requirements(neoforge, NEOFORGE_DESCRIPTOR, version, family, require)
    return required_projects(jar, required)


def plan_uploads(root, jars_dir, version):
    """One upload per family. The folder must hold exactly these jars of this version, each checked against its family."""
    families = release_families(root)
    uploads, problems = [], []
    for family in families:
        jar = jars_dir / jar_name(version, family)
        if not jar.is_file():
            task = "-p release/forge-1.20.1 releaseJar" if family.forge else "-p release releaseJars"
            problems.append(f"Missing {jar.name}. Build it with ./gradlew {task} first.")
            continue
        try:
            projects = inspect_jar(jar, family, version)
        except ReleaseError as error:
            problems.append(str(error))
            continue
        tags = [(minecraft, "minecraft") for minecraft in family.minecraft]
        tags += [(tag, "loader") for _, tag in family.loaders]
        tags += [(name, "environment") for name in ENVIRONMENT_TAGS]
        uploads.append(Upload(family, jar, display_name(version, family), tags, projects))
    # Jars of earlier versions may sit in a local build folder; any other jar of this version is a mistake.
    expected = {jar_name(version, family) for family in families}
    for extra in sorted(path.name for path in jars_dir.glob(f"{FILE_PREFIX}-{version}+*.jar")
                        if path.name not in expected):
        problems.append(f"Unexpected {extra}: no Minecraft family in {VERSIONS} or {FORGE} makes it.")
    if problems:
        raise ReleaseError("\n".join(problems))
    return uploads


class CurseForge:
    def __init__(self, token):
        self.token = token

    def call(self, path, data=None, content_type=None):
        headers = {"X-Api-Token": self.token, "User-Agent": USER_AGENT}
        if content_type:
            headers["Content-Type"] = content_type
        req = urllib.request.Request(API + path, data=data, headers=headers, method="POST" if data else "GET")
        try:
            with urllib.request.urlopen(req, timeout=120) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            raise ReleaseError(f"CurseForge answered {error.code} for {path}: "
                               f"{error.read().decode(errors='replace')[:500]}")
        except urllib.error.URLError as error:
            raise ReleaseError(f"Could not reach CurseForge for {path}: {error.reason}")


def tag_kind_matches(kind, type_slug):
    if kind == "minecraft":
        return type_slug.startswith("minecraft-")
    return type_slug == {"loader": "modloader", "environment": "environment"}[kind]


def resolve_tags(curseforge, uploads):
    """Maps every (name, kind) tag the uploads use to one CurseForge game version id, or fails listing every problem."""
    versions = curseforge.call("/game/versions")
    type_slugs = {entry["id"]: entry.get("slug", "") for entry in curseforge.call("/game/version-types")}
    ids, problems = {}, []
    for name, kind in sorted({tag for upload in uploads for tag in upload.tags}):
        candidates = [v for v in versions if v["name"] == name]
        if len(candidates) > 1:
            candidates = [v for v in candidates if tag_kind_matches(kind, type_slugs.get(v["gameVersionTypeID"], ""))]
        if len(candidates) == 1:
            ids[(name, kind)] = candidates[0]["id"]
        else:
            problems.append(f"{name} ({kind}): " + ("no such tag" if not candidates else "more than one tag"))
    if problems:
        raise ReleaseError("CurseForge tags that can't be used:\n  " + "\n  ".join(problems))
    return ids


def multipart(fields, file_field, file_path):
    boundary = uuid.uuid4().hex
    body = bytearray()
    for name, value in fields.items():
        body += f"--{boundary}\r\nContent-Disposition: form-data; name=\"{name}\"\r\n\r\n".encode()
        body += value.encode() + b"\r\n"
    body += (f"--{boundary}\r\nContent-Disposition: form-data; name=\"{file_field}\"; filename=\"{file_path.name}\"\r\n"
             "Content-Type: application/java-archive\r\n\r\n").encode()
    body += file_path.read_bytes() + b"\r\n" + f"--{boundary}--\r\n".encode()
    return bytes(body), f"multipart/form-data; boundary={boundary}"


def upload_metadata(upload, tag_ids, notes, version):
    metadata = {"changelog": notes, "changelogType": "markdown", "displayName": upload.display_name,
                "gameVersions": [tag_ids[tag] for tag in upload.tags], "releaseType": release_type(version)}
    if upload.required_projects:
        metadata["relations"] = {"projects": [{"slug": slug, "type": "requiredDependency"}
                                              for slug in upload.required_projects]}
    return metadata


def run(argv, root=ROOT, connect=CurseForge, out=print):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--tag", help="the release tag, vX.Y.Z")
    parser.add_argument("--project", help="CurseForge project id")
    parser.add_argument("--jars", default=str(root / JARS), help="folder with the release jars")
    parser.add_argument("--notes-out", help="write this version's changelog section to this file")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--verify", action="store_true")
    mode.add_argument("--dry-run", action="store_true")
    mode.add_argument("--check", action="store_true")
    args = parser.parse_args(argv)

    version = read_properties(root / "gradle.properties")["mod_version"]
    if not args.verify:
        if not args.tag:
            parser.error("--tag is required unless --verify is given")
        if args.tag != f"v{version}":
            raise ReleaseError(f"Tag {args.tag} does not match mod_version {version} in gradle.properties.")

    uploads = plan_uploads(root, Path(args.jars), version)
    for upload in uploads:
        requires = f", requires {', '.join(upload.required_projects)}" if upload.required_projects else ""
        out(f"{upload.jar.name}: \"{upload.display_name}\", {release_type(version)}, "
            f"{', '.join(name for name, _ in upload.tags)}{requires}")
    out(f"{len(uploads)} jars: one per Minecraft family and one for Forge.")
    if args.verify:
        return

    notes = changelog_section(root, version)
    if args.notes_out:
        Path(args.notes_out).write_text(notes, encoding="utf-8")
    if args.dry_run:
        out(f"\nChangelog:\n{notes}")
        return

    token = os.environ.get("CURSEFORGE_TOKEN", "")
    if not token:
        raise ReleaseError("CURSEFORGE_TOKEN is not set.")
    if not args.check and not args.project:
        raise ReleaseError("--project is required to upload. Set the CURSEFORGE_PROJECT_ID repository variable.")
    curseforge = connect(token)
    tag_ids = resolve_tags(curseforge, uploads)
    out("All CurseForge tags found.")
    if args.check:
        return

    for index, upload in enumerate(uploads):
        metadata = upload_metadata(upload, tag_ids, notes, version)
        body, content_type = multipart({"metadata": json.dumps(metadata)}, "file", upload.jar)
        try:
            result = curseforge.call(f"/projects/{args.project}/upload-file", body, content_type)
        except ReleaseError as error:
            left = ", ".join(u.jar.name for u in uploads[index:])
            raise ReleaseError(f"{error}\nNot uploaded: {left}")
        out(f"Uploaded {upload.jar.name} as file {result.get('id')}")


def main():
    try:
        run(sys.argv[1:])
    except ReleaseError as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
