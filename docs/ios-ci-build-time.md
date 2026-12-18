# iOS IPA build time

## Baseline from 8–11 December 2026

Five successful GitHub Release builds spent 95–97% of the app build step in Gradle.
Each ran `linkReleaseFrameworkIosArm64` twice. The second invocation marked
`compileKotlinIosArm64` up to date but ran the link again.

Times are minutes and seconds. **Total** runs from dispatch to workflow completion.
**Before Mac** includes scheduling and any earlier jobs. **Mac job** includes setup,
the app build, packaging, upload and cleanup. The two Gradle calls are *inside* the app build.

| Run | Total | Before Mac | Mac job | App build | Standalone Gradle | Gradle in Xcode |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [Artifact 76](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48733276435/job/149807482757) | 40:18 | 0:04 | 40:13 | 38:20 | 26:02 | 10:21 |
| [Artifact 75](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48678877171/job/149624124702) | 61:41 | 0:05 | 61:35 | 59:35 | 42:32 | 14:27 |
| [Artifact 74, dev](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48658976839/job/149554433853) | 77:20 | 6:38 | 70:42 | 68:29 | 48:39 | 16:44 |
| [Public release 1](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48015378533/job/147303138927) | 43:47 | 0:12 | 43:14 | 41:30 | 27:40 | 11:53 |
| [Artifact 51, dev](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/47949986642/job/147085250213) | 71:07 | 10:17 | 60:49 | 59:07 | 44:51 | 12:12 |

GitHub provides run, job and step timestamps. Gradle reports each invocation's
duration in its success line. The public release also spent 7 seconds in its gate
before the Mac job and 21 seconds waiting for and running publication afterward.
These runs used different commits and runner instances.

### Where the time went on dev

Artifact 74 spent 6:38 before the job, including 6:36 from job creation to runner start.
Setup, checkout, version and toolchain checks took 0:17. Nuvio Engine took 0:04
and Swift package resolution took 1:12. The app build took 68:29. Packaging and
verification took 0:20, upload 0:07 and cleanup 0:13. The IPA was unsigned.

Within the standalone Gradle call, log timestamps suggest about 5 minutes for
startup, dependency work, interop and resource generation, 13 minutes for Kotlin
compilation and 31 minutes for the framework link. These boundaries are approximate.
Gradle can delay task headers and Xcode buffered its entire Gradle log. The second
call took 16:44 including resource sync and framework assembly. The remaining 3:06
of the app step includes Xcode work, runtime checks and command overhead.

The three latest successful GitHub Debug builds also took
[39:04](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48778125499),
[49:20](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48743464242)
and [41:46](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48737245303)
with one Gradle call each. GitHub reported that runs
[71](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48564440455)
and [72](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48567622082)
failed to acquire a runner after about 15 minutes each. Neither ran a build step.

## GitHub Actions experiments on 12 December

These are unsigned, full-distribution Release builds on separate GitHub Macs.
Total includes queueing, artifact upload and cleanup. The compile and link times
come from Kotlin's own task reports, rounded to the nearest second. They are
part of the total. Different runners can vary considerably.

| Run | IPA build | Total | Compile | Link | Change under test |
| --- | ---: | ---: | ---: | ---: | --- |
| [84](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48874482844) | 186 | 54:39 | 12:14 | 32:53 | Single Xcode integration and cold dependencies |
| [86](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48884022607) | 188 | 39:25 | 10:26 | 18:07 | Warm dependencies, including 2:53 before the job |
| [87](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48890544179) | 189 | 40:10 | 11:57 | 18:57 | Smaller heap and three native threads |
| [88](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48896653641) | 190 | 42:22 | 14:17 | 18:00 | Size optimization, subsequently removed |
| [89](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48902787218) | 191 | 27:11 | 7:05 | 12:03 | JDK 25 and compact object headers |
| [90](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48906514025) | 192 | 34:55 | 8:56 | 17:52 | Populate encrypted Gradle build cache |
| [91](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48934065376) | 193 | 23:56 | 0:07 | 15:59 | Reuse compilation, repeat linking |
| [92](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48936358421) | 194 | 20:26 | 4:08 | 10:17 | Save framework, Kotlin classes and Gradle history |
| [93](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48938216228) | 195 | 31:38 | 8:33 | 15:12 | Gradle history restored, both tasks reran |
| [94](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48941207570) | 196 | 29:02 | 8:32 | 13:34 | Populate encrypted Gradle cache and fingerprint link inputs |
| [95](https://github.com/CoreyHayward/NuvioPlusIPTV-IOS/actions/runs/48943874906) | 197 | 6:02 | 0:10 | Reused | Same Kotlin inputs, new build number and runner |

Run 95 spent 4 seconds waiting for a runner, 46 seconds resolving Swift
packages, 13 seconds restoring dependencies, 7 seconds restoring and decrypting
task outputs, 4:01 building the app, 16 seconds packaging and 3 seconds
uploading. The remaining 32 seconds cover setup, reporting, cleanup and gaps
between steps. The equivalent build without a matching framework, run 94,
exceeded 20 minutes. This is a repeat-build improvement, with no upper bound
on a full rebuild or queue delay.

## How reuse works

The GitHub workflow runs the Xcode integration once. It still builds the app
and widget, syncs Compose resources, checks runtime configuration and packages
a new unsigned IPA. Release builds read the build number from the app bundle
and retain the existing shared version code scale of 100. Increasing the build
number alone no longer changes generated Kotlin sources.

Use the same branch for the workflow and the source checkout. The caches run
only when both point to the same commit. Gradle modules and native dependency
binaries use a separate dependency cache. Release builds with the optional
random `IOS_GRADLE_CACHE_KEY` Actions secret also use an encrypted archive.
Kotlin's Gradle plugin excludes Apple frameworks from its regular build cache
because they can contain symbolic links. The encrypted archive preserves the
framework, the SHA-256 digest of its link inputs and Gradle's build cache.

The workflow selects an archive by Xcode build, OS, architecture, build scripts,
Gradle configuration, source tree, marketing version and cache key ID. Gradle
checks its own compilation inputs before returning a cached Kotlin library. The
iOS Release link task also compares the actual link files, compiled Kotlin
and generated runtime settings against the saved digest before reusing the
framework. A mismatch requires a new link. Different cache scopes, new Kotlin
sources, key rotation and eviction can require a full rebuild. No plaintext
project cache, raw reports or generated settings are uploaded separately.
The workflow artifact contains only the unsigned IPA.

To reproduce, run **Build IPA Artifact** on GitHub with **Release** selected,
using the same branch for both workflow and checkout. After a successful run,
increment `CURRENT_PROJECT_VERSION` and build again. Check the job summary for
`compileKotlinIosArm64 FROM-CACHE` and the framework reuse message. Compare
workflow creation and completion times and verify both bundle versions in
the IPA. A successful build and archive check do not establish device behavior.
