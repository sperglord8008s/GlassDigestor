# Current project status

**GlassDigestor** is the canonical product and repository. [Project map](PROJECT-MAP.md)
explains the code; [continuation](continuation.md) records reproducible commands.

## Current development build

**`main` · 0.6.0-pre-alpha.21 / code 27** includes the detective artwork,
Glass Recover and platform-first MPV still previews in the same app.
[Download a development APK](../README.md#install) or inspect the
[Android and host checks](https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android.yml?query=branch%3Amain)
and [worker tests](https://github.com/sperglord8008s/GlassDigestor/actions/workflows/android-worker-runtime.yml?query=branch%3Amain)
for the revision you are using.

- [Automatic recovery](glass-recover-batch.md) accepts up to 64 damaged files
  and 64 working examples. It checks all readable pairs and exports individual
  files by source, with a manifest of attempts, duplicates and failures.
- [Manual recovery](glass-recover-capabilities.md) includes MP4 packet copying,
  fragment carving, AAC and H.264 extraction, reference-assisted slice recovery
  and silent MP4 reconstruction with estimated timing.
- [MPV stills](media-still-previews.md) use a separate raster output. The worker
  checks report writes against input, reference, payload and raster descriptors.
  The x86 emulator suite covers 19 contracts across Android APIs 26 and 35.
  The lab does not load native MPV. ARM64 execution, long background jobs
  and real document-provider behavior still need handset testing.

## Published save point

[**0.6.0-pre-alpha.20 / code 26**](https://github.com/sperglord8008s/GlassDigestor/releases/tag/v0.6.0-pre-alpha.20),
exact source `691a4b1`, merged through PR #24 as `a42b01b`.

- PhotoRec adapter 6 recovers larger MPEG streams with separate 64 MiB data /
  8 MiB PDF read budgets. Every original header remains; continuation omissions
  need independently bounded owners and never invent inner file extents.
- The real NIST L0_Video pipeline exports **6/6 reference files byte-for-byte**,
  improved from 5/6. All 79 additional exports and 28,890 original PhotoRec
  occurrences remain. Only this corpus case is acquired/pinned/scored.
- Remaining labels use Information, Details, Source or Associations. Legacy
  report/type identities and raw values remain compatible.
- Report transfers validate completion length/SHA before parsing and retry only
  immutable reads. App and laboratory JNI/assets outputs are independently owned;
  combined builds pass.
- All **241 host Android cases**, both five-job source/PR gates, required native/
  generic/80/256 MiB/PDF checks, assembly/lint and static APK checks pass.
- All **13 actual x86 API 26/35 contracts** pass, including exact generated 9 MiB
  MPEG bytes, all 4,608 pack rows, restart/truncation and descriptor/source checks.
- All **14 public assets**, six original CI files and 118 component-source ZIP
  members passed independent audits: 89 exact repository files and 29 pinned
  upstream archives. [Release receipt](verification/pre-alpha20-release.json)
  · [Android receipt](verification/android-worker-runtime-691a4b1.json)
  · [NIST actual export](verification/nist-L0-video-native-export.json).

Pre-alpha.19's configurable Binwalk limits, Strings minimum/search/Categories,
compact definitions, draggable scrollbars, zoom/range grids and About/private
log remain available. [Controls](workbench-usability.md).
Production ARM64/full UI/SAF/all-codec/fragmented recovery and full desktop parity
remain separate incomplete acceptance targets. [Current checklist](FEATURE-PARITY.md).
Previous release assets remain immutable fallbacks.

## MPV integration history

The MPV preview work originated in [#25](https://github.com/sperglord8008s/GlassDigestor/pull/25).
Platform decoders run first; bounded isolated MPV stills and an explicit mode
extend image/video/archive previews while keeping observations separate.
Actual host FFV1/TIFF/PPM pixels, display/sample-aspect bounds, 61 independent
model/raster checks, ARM64 JNI and corresponding-source checks pass. All 274
host Android cases passed at `3976f94`; all 31 focused cases pass after the
worker completion fix at `512f032`. See the current checks above for subsequent revisions.

Review corrections reject non-decoder media errors and unsafe report aliases.
Fortified host compilation exposed an ignored rollback result; checked cleanup
and real-file failure tests now pass at both fortification levels. Worker report
EOF is now ordered after main-thread ownership release and data cleanup, with
deterministic blocked-write/same-token/cancellation tests. Runtime failures retain
bounded replies and current focus snapshots without retrying the operation.

The [original test record](verification/pre-alpha21-development-3976f94.json)
includes the failed API 26 immediate-recovery and API 35 focus captures.
The [earlier consolidation](history/branch-consolidation-2026-11-25.json)
retained the original experiment at `savepoint/mpv-frame-foundation-0ef94d3`.

The remaining 29 CFReDS images, fragmented reconstruction, broader format/
knowledge coverage and desktop comparison stay on the queue. The catalog
preserves 534 reference rows and seven disclosed inconsistencies; oracles never
guide production discovery. [Corpus/scoring](../tests/fixtures/nist/README.md).
Historical release narratives are kept under [history](history/development-through-pre-alpha18.md).
