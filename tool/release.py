#!/usr/bin/env python3
"""The steps of a release that need no server, so that they can be tried on any computer.

  tool/release.py check [TAG]    the version and the changelog are ready. With a tag: all three
                                 agree, and the commit is on origin/main
  tool/release.py notes          prints what the changelog says about this version
  tool/release.py add NEW REPO   adds the version that Gradle published to the folder NEW to the
                                 Maven repository in the folder REPO
  tool/release.py sum FOLDER     one checksum of all files in the folder and their names

A version is both libraries, adto-android and adto-android-adid. `add` only ever adds, both or none:
it stops when the version is there already. RELEASING.md has the whole way.
"""
import hashlib
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GROUP, ARTIFACTS = "app.adto", ("adto-android", "adto-android-adid")
GROUP_FOLDER = Path(*GROUP.split("."))
CHECKSUMS = ("md5", "sha1", "sha256", "sha512")
VERSION = re.compile(r"(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?")


def order(version):
    """The sort key of Semantic Versioning: 1.0.0-beta.2, 1.0.0-beta.10, 1.0.0."""
    match = VERSION.fullmatch(version)
    # Maven treats a SNAPSHOT as a version that may change.
    if not match or version.upper().endswith("-SNAPSHOT"):
        sys.exit(f"{version!r} is not a version like 1.2.3 or 1.2.3-beta.1")
    suffix = match[4]
    parts = [(0, int(p), "") if p.isdigit() else (1, 0, p) for p in suffix.split(".")] if suffix else []
    return [int(n) for n in match.group(1, 2, 3)], suffix is None, parts


def current_version(root):
    version = re.search(r"^version=(.*)$", (root / "gradle.properties").read_text(), re.M)[1]
    order(version)
    return version


def changelog(root):
    """Heading and text of each version, the newest first."""
    parts = re.split(r"^## (.*)\n", (root / "CHANGELOG.md").read_text(), flags=re.M)[1:]
    return list(zip(parts[::2], parts[1::2]))


def notes(root):
    version = current_version(root)
    text = [text.strip() for heading, text in changelog(root) if heading.startswith(f"[{version}]")]
    if not text or not text[0]:
        sys.exit(f"CHANGELOG.md says nothing about {version}")
    return text[0]


def check(root, tag=None):
    version = current_version(root)
    notes(root)
    problems = []
    heading = changelog(root)[0][0]
    if not re.fullmatch(re.escape(f"[{version}] - ") + r"\d{4}-\d\d-\d\d", heading):
        problems.append(f"CHANGELOG.md starts with '{heading}', not with '[{version}] - ' and the date")
    if tag is None:
        for problem in problems:
            print(f"before the tag: {problem}")
        return
    if tag != f"v{version}":
        problems.append(f"the tag is {tag}, and gradle.properties says {version}")
    on_main = subprocess.run(["git", "-C", root, "merge-base", "--is-ancestor", "HEAD", "origin/main"])
    if on_main.returncode != 0:
        problems.append("this commit is not on main")
    if problems:
        sys.exit("\n".join(problems))
    print(f"{tag} is ready")


def write_checksums(file):
    for name in CHECKSUMS:
        Path(f"{file}.{name}").write_text(hashlib.new(name, file.read_bytes()).hexdigest())


def metadata(artifact, versions):
    """The list of versions, for Gradle and Maven. A version with a suffix is never the <release>."""
    versions = sorted(versions, key=order)
    stable = [version for version in versions if "-" not in version]
    release = f"\n    <release>{stable[-1]}</release>" if stable else ""
    listed = "\n".join(f"      <version>{version}</version>" for version in versions)
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<metadata>
  <groupId>{GROUP}</groupId>
  <artifactId>{artifact}</artifactId>
  <versioning>
    <latest>{versions[-1]}</latest>{release}
    <versions>
{listed}
    </versions>
    <lastUpdated>{datetime.now(timezone.utc):%Y%m%d%H%M%S}</lastUpdated>
  </versioning>
</metadata>
"""


def look(version, source, module):
    """The versions published before, once it is sure that this one can be added to them."""
    artifact = module.name
    if (module / version).exists():
        sys.exit(f"{artifact} {version} is published already. It never changes: release a new version")

    # What an app gets, all of it and nothing else, and each file as Gradle wrote it.
    files = [f"{artifact}-{version}{end}" for end in (".aar", "-sources.jar", ".pom", ".module")]
    expected = {name + end for name in files for end in ("", *(f".{kind}" for kind in CHECKSUMS))}
    found = {path.name for path in source.iterdir()} if source.is_dir() else set()
    if found != expected:
        sys.exit(f"{source} is not what a release has: {sorted(found ^ expected)}")
    for name in files:
        for kind in CHECKSUMS:
            if (source / f"{name}.{kind}").read_text() != hashlib.new(kind, (source / name).read_bytes()).hexdigest():
                sys.exit(f"{name} does not match its {kind}")

    # A version that is listed and not there, or there and not listed, is a repository to look at first.
    listing = module / "maven-metadata.xml"
    listed = set(re.findall(r"<version>(.*?)</version>", listing.read_text())) if listing.exists() else set()
    there = {path.name for path in module.iterdir() if path.is_dir()} if module.exists() else set()
    if listed != there:
        sys.exit(f"{listing} and the folders beside it differ: {sorted(listed ^ there)}")
    return there


def add(root, new, repo):
    version = current_version(root)
    folder = new / GROUP_FOLDER
    unexpected = {path.name for path in folder.iterdir()} - set(ARTIFACTS) if folder.is_dir() else set()
    if unexpected:
        sys.exit(f"{folder} has what no release has: {sorted(unexpected)}")
    # All of them are looked at before the first one is added.
    published = {artifact: look(version, folder / artifact / version, repo / GROUP_FOLDER / artifact) for artifact in ARTIFACTS}
    for artifact, there in published.items():
        module = repo / GROUP_FOLDER / artifact
        shutil.copytree(folder / artifact / version, module / version)
        listing = module / "maven-metadata.xml"
        listing.write_text(metadata(artifact, there | {version}))
        write_checksums(listing)
        print(f"added {artifact} {version} to {len(there)} published before")


def tree_sum(folder):
    lines = sorted(f"{file.relative_to(folder)} {hashlib.sha256(file.read_bytes()).hexdigest()}\n"
                   for file in folder.rglob("*") if file.is_file())
    if not lines:
        sys.exit(f"{folder} has no files")
    return hashlib.sha256("".join(lines).encode()).hexdigest()


def main(args):
    if args[:1] == ["check"] and len(args) <= 2:
        check(ROOT, *args[1:])
    elif args == ["notes"]:
        print(notes(ROOT))
    elif args[:1] == ["add"] and len(args) == 3:
        add(ROOT, Path(args[1]), Path(args[2]))
    elif args[:1] == ["sum"] and len(args) == 2:
        print(tree_sum(Path(args[1])))
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
