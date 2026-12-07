---
name: emulinkerk-release
description: >-
  Guides the agent through step-by-step checklists to safely compile, tag, release, and promote versions (dev, beta, prod) of EmuLinker-K.
---

# EmuLinker-K Release Management

## Overview
This skill provides strict, manual checklists for building, publishing, and promoting releases of EmuLinker-K across three channels:
- **Dev**: Unversioned development builds attached as assets on the `0.1.2` release and promoted via the `dev` tag.
- **Beta**: A release candidate that testers install with `setup.sh --beta`, promoted via the `beta` tag.
- **Prod**: Production versions, published as a GitHub Release and promoted via the `prod` tag only after explicit confirmation.

### Naming convention
Prod releases are tagged with the **minor** version and titled with the **full** version:
- Version `1.1.0` → git tag `1.1`, GitHub Release on tag `1.1` titled `1.1.0` (a subtitle is optional, e.g. `1.0.2 Crowd-sourced translations`).
- A patch release `1.1.1` does **not** get a new tag or release. The `1.1` tag is moved forward to the new commit, and the existing `1.1` release is retitled `1.1.1` with its assets replaced.

### Release assets
Every prod release has two assets, built together:
- `emulinker-k-<version>.jar`: the server.
- `emulinker-k-<version>.zip`: built by the `buildRelease` Gradle task. It contains `EmuLinker-K/` with the start/stop scripts, `quickstart.txt`, `LICENSE.txt`, `NOTICE.txt`, `conf/` (`emulinker.cfg`, `log4j2.properties`, `language.properties`, `access.cfg`) and `lib/` with the jar. Windows users install from this zip.

---

## How `setup.sh` and `start-server.sh` find releases

Users always run `setup.sh` from `master`, but it reads everything else from other refs. Get this chain right before moving any tag:

| Command | Manifest read | Jar from | Scripts and `questions.txt` from |
|---|---|---|---|
| `setup.sh` | `release/prod.txt` at the `prod` tag | `downloadUrl` in that manifest | the ref named by its `tag=` |
| `setup.sh --beta` | `release/beta.txt` at the `beta` tag | `downloadUrl` in that manifest | the ref named by its `tag=` |
| `setup.sh --tag <ref>` | `release/prod.txt` at `<ref>` | `downloadUrl` in that manifest | the ref named by its `tag=` |

- The `conf/` files are only downloaded on a fresh install. Upgrades keep the user's config.
- The jar is saved as `lib/emulinker-k-<version>.jar`, using `version=` from the manifest. The `start-server.sh` fetched from `tag=` must launch that exact file name, so `tag=` must point at a commit whose start scripts carry the same version.
- `setup.sh` records the channel in `release-channel.txt` in the install directory: `beta` only when `--beta` was passed (the `prod` and `beta` tags often point at the same commit, so the flag is the only way to tell), `prod` otherwise.
- On every start, `start-server.sh` reads `release-channel.txt` and compares its jar version with `version=` in `beta.txt` at the `beta` tag (beta installs) or `prod.txt` at the `prod` tag (everything else), and prints "Update Available" with the matching `setup.sh` command if they differ. Keep `beta.txt` at or ahead of prod, or beta installs stop seeing prod updates.
- A changed `start-server.sh` only reaches users through the ref named by the manifest's `tag=`. If beta testers need new scripts, set `tag=beta` and move the `beta` tag past the change.
- Changing a manifest on `master` has **no effect** until the corresponding tag (`prod` or `beta`) is moved to a commit that contains the change.

---

## Branch rules
- The **version bump commit** (step P3 below) may be pushed directly to `master`. This is the only exception.
- Every other change, including the `prod.txt`, `beta.txt` and `dev.txt` manifests, goes through a pull request.
- Moving the `prod`, `beta` or `dev` tags changes what users install. Always get explicit confirmation first.

---

## Workflow (Instruction-Only)

> [!IMPORTANT]
> **Pre-Execution Confirmation Rule**: Because release actions occur infrequently (often months apart), the agent **must explicitly write down, enumerate, and present the exact checklist steps and terminal commands** it will run to the user in chat before taking any action. Specifically, before making any code modification, compile, git commit, tag creation, push, or GitHub Release, the agent must present the list of planned actions and wait for the user to explicitly reply and confirm (e.g. "Proceed").

### A. Development Build Workflow (`dev`)
Use this workflow to build and distribute an unversioned development build for internal testing without changing build files or creating official GitHub releases.

1. **Verify Formatting & Linting**:
   ```bash
   ./gradlew spotlessCheck
   ```
2. **Compile the JAR** in production mode with the `prerelease` flag:
   ```bash
   ./gradlew jar -PprodBuild=true -Pprerelease=true
   ```
3. **Rename** the output JAR in `emulinker/build/libs/` to `emulinker-k-DEV.jar`.
4. **Upload** it to the very first release (`0.1.2`), overwriting the existing asset:
   ```bash
   gh release upload 0.1.2 emulinker/build/libs/emulinker-k-DEV.jar --clobber
   ```
5. **Update the dev manifest** `release/dev.txt` through a pull request if it changed:
   ```properties
   tag=dev
   version=DEV
   downloadUrl=https://github.com/hopskipnfall/EmuLinker-K/releases/download/0.1.2/emulinker-k-DEV.jar
   ```
6. **Move the `dev` tag** to the commit to test (after confirmation):
   ```bash
   git fetch origin --tags
   git tag -f dev <commit>
   git push origin refs/tags/dev --force
   ```

---

### P. Production Release Workflow (`prod`)
Use this workflow to prepare a stable production version. Steps P1 to P7 have no effect on users; the release stays a draft. The beta workflow (B) can then be used to test the build before publishing (P8 onwards).

1. **P1. Request the target version.** **MANDATORY**: ask the user for the full version string (e.g. `1.1.0`). Do not guess. The tag is its `major.minor` (`1.1`).
2. **P2. Bump the version** to `<version>` in all three places (the `verify-version` CI check fails if they disagree):
   - `version = "<version>"` in `emulinker/build.gradle.kts`
   - `JAR_FILE="./lib/emulinker-k-<version>.jar"` in `release/start-server.sh`
   - `set "JAR_FILE=lib\emulinker-k-<version>.jar"` in `release/start-server.bat`

   Leave `release/prod.txt` and `release/beta.txt` alone in this commit.
3. **P3. Validate, commit and push directly to `master`:**
   ```bash
   ./gradlew spotlessCheck test
   git add emulinker/build.gradle.kts release/start-server.sh release/start-server.bat
   git commit -m "Bump version to <version>"
   git push origin master
   ```
4. **P4. Build the jar and zip** from that commit, with the prerelease flag off:
   ```bash
   ./gradlew clean jar buildRelease -PprodBuild=true -Pprerelease=false
   ```
   Outputs: `emulinker/build/libs/emulinker-k-<version>.jar` and `emulinker/build/distributions/emulinker-k-<version>.zip`. Check that the zip has the same layout as the previous release's zip (`unzip -l`), and that the server logs `EmuLinker-K version <version>` at startup.
5. **P5. Create the tag** on the bump commit. A tag alone has no effect on users. Use a lightweight tag like the earlier ones:
   ```bash
   git tag <major.minor> <bump commit>
   git push origin refs/tags/<major.minor>
   ```
   For a patch release, move the existing tag instead (after confirmation): `git tag -f <major.minor> <bump commit>` and `git push origin refs/tags/<major.minor> --force`.
6. **P6. Write release notes** covering everything since the last prod release (`git log prod..master`). Lead with a Quick Start (the `setup.sh` command for Linux/macOS, and "download the zip and run `start-server.bat`" for Windows), then notable changes, then fixes. Link `https://github.com/hopskipnfall/EmuLinker-K/compare/<previous tag>...<major.minor>`.
7. **P7. Create the draft release** with both assets:
   ```bash
   gh release create <major.minor> --draft --verify-tag --title "<version>" \
     --notes-file <notes file> \
     emulinker/build/libs/emulinker-k-<version>.jar \
     emulinker/build/distributions/emulinker-k-<version>.zip
   ```
   For a patch release, update the existing release instead: `gh release edit <major.minor> --title "<version>"` and `gh release upload <major.minor> <jar> <zip> --clobber`, then delete the old version's assets.

   Draft releases have no public download URLs, so they cannot be used for beta testing. Use workflow B for that.
8. **P8. Publish** the draft once the user approves (on GitHub, or `gh release edit <major.minor> --draft=false`).
9. **P9. Update the prod manifest** `release/prod.txt` through a pull request:
   ```properties
   tag=<major.minor>
   version=<version>
   downloadUrl=https://github.com/hopskipnfall/EmuLinker-K/releases/download/<major.minor>/emulinker-k-<version>.jar
   releaseNotes=https://github.com/hopskipnfall/EmuLinker-K/releases/tag/<major.minor>
   ```
10. **P10. Obtain explicit confirmation.** **CRITICAL**: ask the user in bold, e.g. **"Are you sure you want to update the prod tag to point to this commit?"**. Do not continue until they reply.
11. **P11. Move the `prod` tag** to the merge commit of P9 (the commit must contain the new `prod.txt`):
    ```bash
    git fetch origin --tags
    git tag -f prod <merge commit>
    git push origin refs/tags/prod --force
    ```
12. **P12. Point beta at the published release** if beta testers should stay on it: update `beta.txt` so its `downloadUrl` uses the published release (`releases/download/<major.minor>/...`), merge, and move the `beta` tag as in workflow B.

---

### B. Beta Workflow (`beta`)
Use this workflow to let testers install a release candidate with `setup.sh --beta`, usually the jar built in P4 while the prod release is still a draft.

1. **B1. Host the jar at a public URL.** While the prod release is a draft, attach the jar to the old `0.6.3` pre-release, which is reused as a hosting spot:
   ```bash
   gh release upload 0.6.3 emulinker/build/libs/emulinker-k-<version>.jar
   ```
   Verify that `https://github.com/hopskipnfall/EmuLinker-K/releases/download/0.6.3/emulinker-k-<version>.jar` downloads the same file. Remove the asset once the prod release is published and beta points at it (P12).
2. **B2. Update the beta manifest** `release/beta.txt` through a pull request:
   ```properties
   tag=beta
   version=<version>
   downloadUrl=https://github.com/hopskipnfall/EmuLinker-K/releases/download/0.6.3/emulinker-k-<version>.jar
   releaseNotes=https://github.com/hopskipnfall/EmuLinker-K/releases/tag/<major.minor>
   ```
   `tag=beta` makes testers get the scripts from the same commit as the manifest, so script changes merged since the last release reach them too. Whatever `tag=` names, its `start-server.sh` must launch `emulinker-k-<version>.jar`.
3. **B3. Obtain explicit confirmation** to move the `beta` tag, then move it to the merge commit of B2 (it must contain the new `beta.txt`):
   ```bash
   git fetch origin --tags
   git tag -f beta <merge commit>
   git push origin refs/tags/beta --force
   ```
4. **B4. Tell the user how to test:**
   ```bash
   curl -fsSL https://raw.githubusercontent.com/hopskipnfall/EmuLinker-K/master/release/setup.sh | bash -s -- --beta
   ```
   Until prod is promoted, `start-server.sh` will print "Update Available" (beta version vs prod version) and then start normally.

---

## Common Mistakes

1. **Forgetting User Prompts**: Moving the `prod`, `beta` or `dev` tags without asking the user for confirmation first.
2. **Missing Prerelease Flag**: Forgetting `-Pprerelease=false` for prod builds, or `-Pprerelease=true` for dev builds. The flag only changes the displayed version string (`<version> (pre-release)`).
3. **Partial version bump**: Updating `build.gradle.kts` but not the jar name in `start-server.sh` and `start-server.bat`. CI's `verify-version` check fails, and `setup.sh` installs a start script that looks for a jar that does not exist.
4. **Forgetting the zip**: Uploading only the jar. Windows users install from the zip.
5. **Editing a manifest but not moving its tag**: `setup.sh` reads `prod.txt` and `beta.txt` from the `prod` and `beta` tags, not from `master`.
6. **Using a draft release URL for beta**: Draft assets are not publicly downloadable.
7. **Local Tag Sync Issues**: Run `git fetch origin --tags` before moving a tag, so the move starts from the remote state.
