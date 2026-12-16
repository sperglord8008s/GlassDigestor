<p align="center">
  <img src="app/src/main/res/drawable-nodpi/detective_mark.webp" width="144" alt="GlassDigestor’s hand-drawn detective looking through a magnifying glass" />
</p>
<h1 align="center">GlassDigestor</h1>
<p align="center">
  <strong>Inspect files, recover damaged recordings and explore Android apps.</strong><br/>
  Free and open source. Runs offline on your Android device.
</p>
<p align="center">
  <a href="https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android.yml?query=branch%3Amain+is%3Asuccess"><strong>Get the current APK</strong></a> &nbsp;·&nbsp;
  <a href="#recover-and-view-files">Recover files</a> &nbsp;·&nbsp;
  <a href="#explore-the-workbench">Explore the tools</a> &nbsp;·&nbsp;
  <a href="docs/STATUS.md">Project status</a> &nbsp;·&nbsp;
  <a href="#build-and-contribute">Contribute</a>
</p>
<p align="center">
  <a href="https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android.yml?query=branch%3Amain"><img alt="Android and host checks on main" src="https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android.yml/badge.svg?branch=main" /></a>
  <a href="https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android-worker-runtime.yml?query=branch%3Amain"><img alt="Android worker tests on main" src="https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android-worker-runtime.yml/badge.svg?branch=main" /></a>
  <img alt="Android 8.0 or later on ARM64" src="https://img.shields.io/badge/Android-8.0%2B_%C2%B7_ARM64-59e1ca?labelColor=101920" />
  <a href="LICENSE"><img alt="GPL-3.0-only frontend" src="https://img.shields.io/badge/license-GPL--3.0--only-ffbc66?labelColor=101920" /></a>
</p>

A recording stops playing, an archive contains an unfamiliar file, or an APK mentions a
domain you want to trace. GlassDigestor lets you follow each finding back to the
original bytes, preview what survived and save a separate copy.

**Everything lives on [`main`](https://github.com/sperglord8008s/GlassDigestor/tree/main).**
Glass Recover, MPV still previews and the Detect It Easy workbench ship in one development APK.

## Install

| Choose a build | Where to get it |
| --- | --- |
| **Current development build** · includes automatic video recovery and MPV stills | Sign in to GitHub and open the newest [successful build on main](https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android.yml?query=branch%3Amain+is%3Asuccess). Under **Artifacts**, download the ZIP ending in **`-arm64-debug`**. Extract the APK, SHA-256 file and build manifest. |
| **Published checkpoint** · pre-alpha.20 | [Download the archived APK and sources](https://github.com/sperglord8008s/GlassDigestor/releases/tag/v0.6.0-pre-alpha.20). This earlier build predates Glass Recover and MPV still previews. |

Use an **ARM64 device with Android 8.0 or later**. Check the APK against the included
SHA-256 before installing. Tap the app title to see the build and source revision.

> [!IMPORTANT]
> These are debug-signed pre-alpha builds. Different builds can use different signing keys.
> If Android rejects an update, keep the existing installation and back up your work
> before considering an uninstall. [Build identity and signing](docs/build-versioning.md)

## Recover and view files

### Run an automatic recovery

1. Open **Glass Recover → Add damaged files**. Select up to **64 recordings**. You can reopen the picker to add more.
2. Use **Add working references** for up to **64 healthy examples**. Recordings from the same camera and settings are especially useful. You can also run without examples.
3. Tap **Choose export folder and recover all**. Confirm a folder to start the job. Progress and cancellation are available in Glass Recover.

**50 damaged recordings × 50 working examples = 2,500 comparisons.** The app tries every
readable pair, including low-ranked matches. It runs independent recovery methods once
per source or scan window. This includes copying readable MP4 packets, carving embedded
files and fragments, and searching for AAC and H.264 data.

Open the new **`Glass-Recover-…`** folder to find individual files grouped by damaged
recording. Each distinct output is saved once per source. **`manifest.jsonl`** records
which attempts produced each file, along with duplicates, partial results and failures.
Cancellation leaves completed files in place.

Large jobs can take hours and need storage for working copies and exports. Android
can interrupt a long job. Automatic batches cannot resume yet. [Batch guide and limits](docs/glass-recover-batch.md)

<details>
<summary><strong>My MP4 lost its movie metadata. What can I save?</strong></summary>

Add a healthy H.264 MP4 with matching settings. Analyze both files and select the
damaged media payload or a range up to 64 MiB. Choose **Search for H.264 across gaps**
to look between audio chunks and damaged bytes. Use **Recover contiguous H.264**
when you know where a video run begins.

Save the ZIP for raw H.264 and its source map. If the recovered pictures decode
and can be timed, the ZIP also includes a silent MP4 with an estimated frame rate.
This method cannot restore the original audio, timestamps or missing frames.
[Recovery capabilities](docs/glass-recover-capabilities.md)

</details>

### Find files inside another file

Choose **… → Gallerize → Files** to explore PhotoRec and Binwalk findings. Tap a
card to preview it, then use **Save file** or **Export files (ZIP)**. For archives,
open **Archive → Gallery** to browse individual members and nested folders.

Android handles previews first. When a supported decoder declines an image or video,
GlassDigestor can try an **MPV still image**. A recovered frame shows what the decoder
could read. It cannot establish that the entire video plays.

[Recovered files](docs/recovered-file-gallery.md) · [Archive gallery](docs/archive-file-gallery.md) ·
[PDF pages](docs/pdf-page-previews.md) · [MPV previews](docs/media-still-previews.md) ·
[Input limits](docs/input-budgets.md)

## Explore the workbench

| Start with | What you can learn |
| --- | --- |
| **Scan / Rescan** and **File info** | Identify formats with Detect It Easy, compare eight whole-file digests and inspect media tracks, EXIF and XMP metadata. |
| **Strings**, **Hex** and **Entropy** | Find URLs, identifiers or other patterns, see why a string matched and inspect the surrounding bytes. |
| **Tools** | Navigate PE, ELF and Mach-O structures, imports, symbols, resources, memory maps and disassembly. |
| **APK / SDKs** and **Explore** | Inspect DEX and smali, manifests, resources, signing certificates, SDK matches, installed packages and visible services. |
| **Batch** and **Reports** | Repeat scans with consistent settings, compare files and export detailed results across pages. |

<details>
<summary><strong>See the package browser and a highlighted string match</strong></summary>

<p align="center">
  <img src="docs/images/pre-alpha17-explore.png" width="252" alt="Two example apps with package IDs matching a filter" />
  &nbsp;
  <img src="docs/images/pre-alpha17-string-reason.png" width="256" alt="A CVE identifier highlighted in a string with the rule that matched it" />
</p>

These [host-rendered examples](docs/text-investigation-ui.md#host-rendered-examples)
use sample data from pre-alpha.17. A matching string alone cannot establish a vulnerability.

</details>

**Privacy.** No account, ads, telemetry or Android `INTERNET` permission. The app
reads selected applications as data and never launches them for inspection.
**Search…** and **Translate…** send selected text to your browser only when you choose
one of those actions. [How text actions work](docs/text-investigation-ui.md)

## Build and contribute

Start with the [project map](docs/PROJECT-MAP.md), [build instructions](docs/continuation.md#reproduce-clean-builds)
and [contributor guide](AGENTS.md). The build uses JDK 17, Gradle 8.11.1, Android SDK 35,
NDK 28.2.13676358, CMake 3.22.1 and Rust 1.90.0.

The [feature checklist](docs/FEATURE-PARITY.md) separates host tests, Android emulator
coverage and remaining device work. ARM64 handset testing, real document providers,
broader codec support and full desktop Detect It Easy parity are still in progress.

[Report an issue](https://github.com/sperglord8008s/GlassDigestor/issues) with the build
identifier, Android version, steps and observed result. Share samples only when you
have permission. [Recovery development](docs/glass-recover-continuation.md) ·
[Design goals](docs/DESIGN-GOALS.md) · [F-Droid preparation](docs/fdroid.md)

---

**GlassDigestor** was previously called **DiE Android**. It is an independent project
with the same Android application ID, `org.diemobile`. It builds on Detect It Easy /
CDiE, Binwalk, PhotoRec, libarchive, libmpv, FFmpeg and other
[credited engines and data sources](docs/workbench-features.md#license).

[GPL-3.0-only frontend](LICENSE) · [Artwork and logo](docs/branding/README.md) ·
[Releases and corresponding sources](https://github.com/sperglord8008s/GlassDigestor/releases).
Upstream components retain their own licenses. Imported Exodus data uses ODbL/DbCL terms.
