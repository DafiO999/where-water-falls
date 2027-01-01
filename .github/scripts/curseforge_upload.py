#!/usr/bin/env python3
"""Checks the release jars and uploads them to CurseForge.

Every release has one jar for each Minecraft version and loader: a Fabric and a NeoForge jar for every version listed in
release/gradle/minecraft.properties, and a Forge jar for the one version in release/forge-1.20.1/gradle.properties. Each
jar becomes one CurseForge file with a display name, its Minecraft version, its loader, Client and Server, the mods it
requires, and this version's section of CHANGELOG.md as its changelog. Files go up oldest Minecraft version first, so the
newest stands at the top of the page. Before anything is uploaded, every jar is opened to confirm it declares the mod
version and exactly its Minecraft version, and that it holds the mod for its loader and no other.

Usage:
  curseforge_upload.py --verify                        check that the folder holds the right jars; no tag needed
  curseforge_upload.py --tag vX.Y.Z --dry-run          also show what would be uploaded; no token or network needed
  curseforge_upload.py --tag vX.Y.Z --check            also resolve every tag on CurseForge; uploads nothing
  curseforge_upload.py --tag vX.Y.Z --project <id>     upload
Options:
  --jars <folder>      the release jars (default build/releases)
  --from <jar name>    upload this jar and those after it, to finish an upload that stopped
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

# The id of each loader in jar names, its CurseForge tag and the descriptor its jars carry.
LOADER_TAGS = {"fabric": "Fabric", "neoforge": "NeoForge", "forge": "Forge"}
FABRIC_DESCRIPTOR = "fabric.mod.json"
DESCRIPTORS = {"fabric": FABRIC_DESCRIPTOR, "neoforge": "META-INF/neoforge.mods.toml", "forge": "META-INF/mods.toml"}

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

# Classes every jar must contain, besides the entry point of its loader.
IMPLEMENTATION_CLASSES = ["WhereWaterFalls", "WatercourseFeature", "UndergroundFeature"]
ENTRY_POINTS = {"fabric": "FabricWaterfalls", "neoforge": "NeoForgeWaterfalls", "forge": "ForgeWaterfalls"}
FORGE_MIXINS = ["where_water_falls.mixins.json", "where_water_falls.refmap.json"]


class ReleaseError(Exception):
    """A problem that must stop the release before anything (else) is published."""


@dataclass(frozen=True)
class Target:
    minecraft: str
    loader: str  # fabric, neoforge or forge


@dataclass
class Upload:
    target: Target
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


def release_targets(root):
    """Every Minecraft version and loader a release covers, oldest Minecraft version first."""
    versions = read_properties(root / VERSIONS)
    if not versions:
        raise ReleaseError(f"{VERSIONS} lists no Minecraft versions.")
    forge = read_properties(root / FORGE).get("minecraft_version")
    if not forge:
        raise ReleaseError(f"{FORGE} has no minecraft_version.")
    targets = [Target(minecraft, loader) for minecraft in versions for loader in ("fabric", "neoforge")]
    return sorted(targets + [Target(forge, "forge")], key=lambda target: version_key(target.minecraft))


def jar_name(version, target):
    return f"{FILE_PREFIX}-{version}+mc{target.minecraft}-{target.loader}.jar"


def display_name(version, target):
    return f"{MOD_NAME} {version} for {LOADER_TAGS[target.loader]} {target.minecraft}"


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


def required_projects(jar, required):
    unknown = sorted(required - PLATFORM_DEPENDENCIES - set(DEPENDENCY_PROJECTS))
    if unknown:
        raise ReleaseError(f"{jar.name}: requires {', '.join(unknown)}, which has no CurseForge project in "
                           "DEPENDENCY_PROJECTS")
    return sorted({DEPENDENCY_PROJECTS[mod] for mod in required if mod in DEPENDENCY_PROJECTS})


def fabric_requirements(metadata, version, target, require):
    """Checks a fabric.mod.json and returns the mod ids it requires."""
    require(metadata.get("id") == MOD_ID, f"Fabric mod id is {metadata.get('id')}, not {MOD_ID}")
    require(metadata.get("version") == version, f"Fabric mod version is {metadata.get('version')}, not {version}")
    depends = metadata.get("depends", {})
    require(depends.get("minecraft") == f"={target.minecraft}",
            f"Fabric declares Minecraft {depends.get('minecraft')}, not ={target.minecraft}")
    return set(depends)


def toml_requirements(metadata, version, target, require):
    """Checks a Forge or NeoForge mods.toml and returns the mod ids it requires."""
    loader = LOADER_TAGS[target.loader]
    mods = [mod for mod in metadata.get("mods", []) if mod.get("modId") == MOD_ID]
    require(len(mods) == 1, f"{DESCRIPTORS[target.loader]} does not describe the mod {MOD_ID} exactly once")
    require(mods[0].get("version") == version, f"{loader} mod version is {mods[0].get('version')}, not {version}")
    dependencies = {entry["modId"]: entry for entry in metadata.get("dependencies", {}).get(MOD_ID, [])}
    minecraft_range = dependencies.get("minecraft", {}).get("versionRange")
    require(minecraft_range == f"[{target.minecraft}]",
            f"{loader} declares Minecraft {minecraft_range}, not [{target.minecraft}]")
    return {mod for mod, entry in dependencies.items()
            if entry.get("type", "required" if entry.get("mandatory", True) else "optional") == "required"}


def inspect_jar(jar, target, version):
    """Confirms the jar is for exactly this Minecraft version and loader and returns the CurseForge projects it requires."""
    def require(condition, message):
        if not condition:
            raise ReleaseError(f"{jar.name}: {message}")

    loader, descriptor = LOADER_TAGS[target.loader], DESCRIPTORS[target.loader]
    try:
        archive = zipfile.ZipFile(jar)
    except zipfile.BadZipFile:
        raise ReleaseError(f"{jar.name}: not a valid jar")
    with archive:
        require(archive.testzip() is None, "damaged archive")
        names = set(archive.namelist())
        require(descriptor in names, f"has no {descriptor}")
        stray = sorted((set(DESCRIPTORS.values()) - {descriptor}) & names)
        require(not stray, f"has {', '.join(stray)}, which the {loader} jar must not carry")
        for cls in IMPLEMENTATION_CLASSES + [ENTRY_POINTS[target.loader]]:
            require(f"wherewaterfalls/{cls}.class" in names, f"has no {loader} build of {cls}")
        for config in FORGE_MIXINS if target.loader == "forge" else []:
            require(config in names, f"has no {config}")
        require(f"data/{MOD_ID}/worldgen/structure/colossal_falls.json" in names, "has no colossal falls structure")
        text = archive.read(descriptor).decode("utf-8")
    if target.loader == "fabric":
        required = fabric_requirements(json.loads(text), version, target, require)
    else:
        required = toml_requirements(tomllib.loads(text), version, target, require)
    return required_projects(jar, required)


def plan_uploads(root, jars_dir, version):
    """One upload per target. The folder must hold exactly these jars of this version, each checked against its target."""
    targets = release_targets(root)
    uploads, problems = [], []
    for target in targets:
        jar = jars_dir / jar_name(version, target)
        if not jar.is_file():
            task = "-p release/forge-1.20.1 releaseJar" if target.loader == "forge" else "-p release releaseJars"
            problems.append(f"Missing {jar.name}. Build it with ./gradlew {task} first.")
            continue
        try:
            projects = inspect_jar(jar, target, version)
        except ReleaseError as error:
            problems.append(str(error))
            continue
        tags = [(target.minecraft, "minecraft"), (LOADER_TAGS[target.loader], "loader")]
        tags += [(name, "environment") for name in ENVIRONMENT_TAGS]
        uploads.append(Upload(target, jar, display_name(version, target), tags, projects))
    # Jars of earlier versions may sit in a local build folder; any other jar of this version is a mistake.
    expected = {jar_name(version, target) for target in targets}
    for extra in sorted(path.name for path in jars_dir.glob(f"{FILE_PREFIX}-{version}+*.jar")
                        if path.name not in expected):
        problems.append(f"Unexpected {extra}: no Minecraft version in {VERSIONS} or {FORGE} makes it.")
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
    parser.add_argument("--from", dest="first", help="upload this jar and those after it")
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
    out(f"{len(uploads)} jars, one for each Minecraft version and loader.")
    if args.verify:
        return

    if args.first:
        names = [upload.jar.name for upload in uploads]
        if args.first not in names:
            raise ReleaseError(f"--from {args.first}: this release has no such jar.")
        uploads = uploads[names.index(args.first):]
        out(f"Uploading the last {len(uploads)}, from {args.first}.")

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
            raise ReleaseError(f"{error}\nContinue with --from {upload.jar.name}\nNot uploaded: {left}")
        out(f"Uploaded {upload.jar.name} as file {result.get('id')}")


def main():
    try:
        run(sys.argv[1:])
    except ReleaseError as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
