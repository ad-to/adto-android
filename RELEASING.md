# Releasing adto-android

Nobody publishes a version without being asked.

A tag `v<version>` publishes `app.adto:adto-android` and `app.adto:adto-android-adid` to
`https://maven.adto.app`, always both and with the same version. That address serves the files of the branch
`maven` in this repository. Only [the release workflow](.github/workflows/release.yml) writes to that branch,
and nobody edits it by hand.

## Every release

1. In a pull request, set the version in `gradle.properties`, in `Version.kt` and in the install lines of
   `README.md`. `CHANGELOG.md` starts with `## [<version>] - <date>`, the date as `2027-01-31`.
   In the first version with `adto-android-adid`, take out the sentence under "Advertising ID" in `README.md` that
   says it comes with the next version. Then delete this step too.
2. Try it. This publishes nothing:
   - `tool/release.py check` says what the changelog still needs.
   - Start the workflow **Release** by hand, for the branch. A pull request that changes `gradle.properties`
     starts it too.
3. Merge with green checks. Then tag the commit on `main`:
   ```bash
   git fetch && git tag v1.2.3 origin/main && git push origin v1.2.3
   ```
4. The workflow checks the tag, runs CI, builds both libraries and tries each in a new app. Then its job
   **publish** may wait for a yes, in the environment `maven`. It adds the files to the branch, and a
   GitHub release follows.
5. When the address has the new version, try it as an app would:
   ```bash
   tool/check_install.sh https://maven.adto.app
   ```

A version with a suffix, such as `1.0.0-beta.1`, is a pre-release: on GitHub, and in `maven-metadata.xml`,
where it can be `<latest>` but never `<release>`. Gradle's `+` and `latest.release` find it all the same.

## When a run fails

| What failed | What to do |
|---|---|
| Any job before **publish** | Nothing is published. For a problem of the runner or the network, re-run the failed jobs. For a mistake in the code, see below. |
| **publish**, and the branch `maven` does not have the version | Nothing is published. Re-run the failed jobs. |
| **publish**, and the branch has the version | It is published. Make the GitHub release by hand, from the tag. |
| **GitHub release** | The version is published. Re-run the failed jobs, not all jobs: a second **publish** stops, because the version is there. |
| All jobs are green, and the address does not have the version | The branch has it. Look at the host that serves the branch. |

A mistake in a tagged commit that was not published: cancel the run and never re-run it, because a re-run keeps its
old commit. Fix the mistake on `main`, delete the tag, and tag the new commit as above:

```bash
git push origin :refs/tags/v1.2.3 && git tag -d v1.2.3
```

Once the branch has the version, a tag never moves.

## A bad version

A published version never changes and never goes away: apps have it in their builds, and Gradle keeps what it
has. Fix the mistake and publish the next version. Say in the changelog and in the GitHub release of the bad one
which version to use instead.

## Where a file comes from

The files have checksums but no PGP signature. GitHub signs a statement of which commit and workflow built
them. To check a file:

```bash
gh attestation verify adto-android-1.2.3.aar --repo ad-to/adto-android --source-ref refs/tags/v1.2.3
gh attestation verify adto-android-adid-1.2.3.aar --repo ad-to/adto-android --source-ref refs/tags/v1.2.3
```

Gradle does not read these statements. An app that uses Gradle's dependency verification lists our checksums,
as for any library without a signature.

## What the workflow needs

All of this comes before the first tag.

- The branch `maven`, which shares no history with `main`. The address serves its files as they are, and
  answers 404 for one that is not there.
- The environment `maven`, only for tags `v*`, and with a reviewer. If it is not there, GitHub makes one without
  protection, and a tag publishes at once. See what it has:
  `gh api repos/ad-to/adto-android/environments/maven --jq .protection_rules`
- Rules in the repository: nobody deletes or force-pushes `maven`, and only an admin makes, moves or deletes
  a tag `v*`.
- No secret. It uses the token that GitHub gives to each run. So who can write to this repository can also change what
  is published: the rules stop mistakes, not a person with write access.
