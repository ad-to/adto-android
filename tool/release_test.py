#!/usr/bin/env python3
"""Tests of release.py, on folders of their own: tool/release_test.py"""
import contextlib
import hashlib
import io
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True
import release  # noqa: E402


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root, self.repo = Path(folder.name, "root"), Path(folder.name, "repo")
        self.module = self.repo / "app/adto/adto-android"
        self.adid = self.repo / "app/adto/adto-android-adid"
        self.root.mkdir()
        self.repo.mkdir()
        quiet = contextlib.redirect_stdout(io.StringIO())
        quiet.__enter__()
        self.addCleanup(quiet.__exit__, None, None, None)

    def version(self, version, heading=None):
        (self.root / "gradle.properties").write_text(f"group=app.adto\nversion={version}\n")
        heading = heading or f"[{version}] - 2027-01-02"
        (self.root / "CHANGELOG.md").write_text(
            f"# Changelog\n\n## {heading}\n\n### Added\n\n- New.\n\n## [0.0.1] - 2026-01-01\n\n- Old.\n")

    def built(self, version):
        """What Gradle publishes for a version, in a folder of its own."""
        self.version(version)
        new = Path(tempfile.mkdtemp(dir=self.root))
        for artifact in ("adto-android", "adto-android-adid"):
            folder = new / "app/adto" / artifact / version
            folder.mkdir(parents=True)
            for end in (".aar", "-sources.jar", ".pom", ".module"):
                file = folder / f"{artifact}-{version}{end}"
                file.write_text(artifact + version + end)
                release.write_checksums(file)
        return new

    def add(self, version):
        release.add(self.root, self.built(version), self.repo)

    def files(self):
        return {path: path.read_bytes() for path in self.repo.rglob("*") if path.is_file()}

    def fails(self, text, call, *args):
        """The call stops with this text, and the repository is what it was."""
        before = self.files()
        with self.assertRaises(SystemExit) as stop:
            call(*args)
        self.assertIn(text, str(stop.exception))
        self.assertEqual(before, self.files())

    def test_a_second_version_leaves_the_first_alone(self):
        self.add("1.0.0-beta.1")
        first = {path: data for path, data in self.files().items() if "metadata" not in path.name}
        self.assertEqual(40, len(first))
        self.add("1.0.0-beta.2")
        now = self.files()
        self.assertEqual(first, {path: now[path] for path in first})
        for module in (self.module, self.adid):
            listing = module / "maven-metadata.xml"
            self.assertIn(f"<artifactId>{module.name}</artifactId>", listing.read_text())
            self.assertRegex(listing.read_text(), r"(?s)<version>1.0.0-beta.1</version>\s*<version>1.0.0-beta.2</version>")
            for name in release.CHECKSUMS:
                expected = hashlib.new(name, listing.read_bytes()).hexdigest()
                self.assertEqual(expected, Path(f"{listing}.{name}").read_text())

    def test_a_library_that_is_newer_than_the_other_gets_a_list_of_its_own(self):
        self.add("1.0.0-beta.1")
        shutil.rmtree(self.adid)  # as it was before there were two
        self.add("1.0.0-beta.2")
        self.assertIn("1.0.0-beta.1", (self.module / "maven-metadata.xml").read_text())
        self.assertNotIn("1.0.0-beta.1", (self.adid / "maven-metadata.xml").read_text())

    def test_both_libraries_are_added_or_none(self):
        for module in (self.module, self.adid):
            new = self.built("1.0.0")
            shutil.rmtree(new / module.relative_to(self.repo))
            self.fails("is not what a release has", release.add, self.root, new, self.repo)
        # One of the two is there already.
        for module in (self.module, self.adid):
            self.add("1.0.0")
            shutil.rmtree(module)
            self.fails("published already", self.add, "1.0.0")
            shutil.rmtree(self.repo / "app")
        # And a file that is wrong in the second one keeps the first one out too.
        new = self.built("1.0.0")
        next((new / self.adid.relative_to(self.repo) / "1.0.0").glob("*.aar")).write_text("other")
        self.fails("does not match its", release.add, self.root, new, self.repo)

    def test_a_library_that_nobody_expects_is_not_published(self):
        new = self.built("1.0.0")
        (new / "app/adto/other/1.0.0").mkdir(parents=True)
        self.fails("other", release.add, self.root, new, self.repo)

    def test_only_a_version_without_a_suffix_is_the_release(self):
        text = release.metadata("adto-android", {"1.0.0-beta.10", "1.0.0-beta.2"})
        self.assertIn("<latest>1.0.0-beta.10</latest>", text)
        self.assertNotIn("<release>", text)
        text = release.metadata("adto-android", {"1.1.0-beta.1", "1.0.0", "1.0.0-rc.1", "0.9.0"})
        self.assertIn("<latest>1.1.0-beta.1</latest>", text)
        self.assertIn("<release>1.0.0</release>", text)

    def test_versions_are_in_the_order_of_semantic_versioning(self):
        versions = ["1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-beta.2", "1.0.0-beta.10", "1.0.0-rc.1", "1.0.0", "1.0.1", "1.10.0"]
        self.assertEqual(versions, sorted(reversed(versions), key=release.order))
        for wrong in ("1.0", "v1.0.0", "1.0.0-SNAPSHOT", "1.0.0-", "../1.0.0", ""):
            self.fails("is not a version", release.order, wrong)

    def test_a_published_version_never_changes(self):
        self.add("1.0.0")
        self.fails("published already", self.add, "1.0.0")

    def test_a_file_that_is_missing_extra_or_changed_is_not_added(self):
        for change in (lambda folder: next(folder.glob("*.aar.sha1")).unlink(),
                       lambda folder: (folder / "extra").touch()):
            new = self.built("1.0.0")
            change(new / "app/adto/adto-android" / "1.0.0")
            self.fails("is not what a release has", release.add, self.root, new, self.repo)
        new = self.built("1.0.0")
        next((new / "app/adto/adto-android" / "1.0.0").glob("*.pom")).write_text("other")
        self.fails("does not match its", release.add, self.root, new, self.repo)
        new = self.built("1.0.0")
        self.version("1.0.1")
        self.fails("is not what a release has", release.add, self.root, new, self.repo)

    def test_a_repository_that_lost_a_version_gets_no_new_one(self):
        self.add("1.0.0")
        (self.module / "1.0.0").rename(self.module.parent / "gone")
        self.fails("differ: ['1.0.0']", self.add, "1.0.1")

    def test_a_repository_with_a_folder_that_is_no_version_gets_no_new_one(self):
        self.add("1.0.0")
        (self.module / "9.9.9").mkdir()
        self.fails("differ: ['9.9.9']", self.add, "1.0.1")

    def test_every_checksum_is_compared(self):
        for name in release.CHECKSUMS:
            new = self.built("1.0.0")
            next((new / "app/adto/adto-android" / "1.0.0").glob(f"*.pom.{name}")).write_text("0")
            self.fails("does not match its", release.add, self.root, new, self.repo)

    def test_the_sum_changes_with_a_file_and_with_a_name(self):
        new = self.built("1.0.0")
        before = release.tree_sum(new)
        self.assertEqual(before, release.tree_sum(self.built("1.0.0")))
        pom = next((new / "app/adto/adto-android" / "1.0.0").glob("*.pom"))
        pom.rename(pom.with_name("other"))
        self.assertNotEqual(before, release.tree_sum(new))
        pom.with_name("other").rename(pom)
        pom.write_text("other")
        self.assertNotEqual(before, release.tree_sum(new))

    def test_check_compares_the_tag_the_version_the_changelog_and_main(self):
        def git(*args):
            subprocess.run(["git", "-C", self.root, "-c", "user.name=t", "-c", "user.email=t@example.com", *args],
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.version("1.0.0-beta.1")
        git("init")
        git("commit", "--allow-empty", "-m", "one")
        git("update-ref", "refs/remotes/origin/main", "HEAD")
        release.check(self.root, "v1.0.0-beta.1")
        self.fails("the tag is v1.0.0,", release.check, self.root, "v1.0.0")
        for heading in ("[Unreleased]", "[1.0.0-beta.1] - Unreleased", "[1.0.0] - 2027-01-02"):
            self.version("1.0.0-beta.1", heading)
            self.fails("CHANGELOG.md", release.check, self.root, "v1.0.0-beta.1")
        self.version("1.0.0-beta.1")
        git("commit", "--allow-empty", "-m", "two")
        self.fails("not on main", release.check, self.root, "v1.0.0-beta.1")

    def test_the_notes_are_the_section_of_this_version_only(self):
        self.version("1.0.0")
        self.assertEqual("### Added\n\n- New.", release.notes(self.root))
        self.version("1.0.0", "[Unreleased]")
        self.fails("says nothing about 1.0.0", release.notes, self.root)


if __name__ == "__main__":
    unittest.main()
