# Glass Recover continuation

Glass Recover is part of `main`. Start with the [project map](PROJECT-MAP.md). Keep
the application ID `org.diemobile` and release APK identities. The original
[design contract](glass-recover-design.md), [checklist](glass-recover-checklist.md)
and [capability matrix](glass-recover-capabilities.md) define the remaining work.

## Implementation map

- `app/src/main/java/org/diemobile/recovery/` contains Android-independent
  FileChannel-based scan, ranking and derivative-copy implementations.
- `RecoveryProbe` translates the results to JSON in `BinaryWorkerService`.
  The activity uses `BinaryWorkerClient` for recovery strategies and MPV.
- `RecoveryActivity` owns SAF pickers, read-only private snapshots, analysis and
  manual tools. It uses `PreparedExport` and hands private snapshots to Gallerize.
- [Automatic recovery](glass-recover-batch.md) is independent of the interactive
  checkpoint. `RecoveryBatchService` runs a single user-initiated foreground job.
  `RecoveryBatch` schedules each source and every reference combination.
  `RecoveryDocuments` and `RecoveryBatchEngine` acquire input and dispatch
  isolated work. `RecoveryBatchFolder` creates SAF documents and writes the log.
  The host matrix runs from `scripts/test-recovery-decode.sh`.
- `RecoveryCheckpoint` commits the analysis, recovery outcomes and private SAF
  handles in Android's no-backup directory. Resume reacquires damaged sources
  and checks size and SHA-256. AAC/ADTS and H.264 Annex B scans can pause
  cooperatively and retain their candidates and restart points. Continue from
  any retained partial scan. A continuation can revisit an open candidate and
  keeps both reports. The limit is eight passes per source and strategy.
- `RecoveryFragmentTrials` saves each ranked outcome before starting the next
  reference. A cancelled batch can resume at the next unrecorded reference or
  export the completed subset. The private store retains exact initialization
  prefixes under the existing 256 MiB budget. Export assembles each unique
  result from its verified prefix and the rehashed damaged source. Completed
  trials can export even if the reference grant has expired. Clearing or
  replacing the saved analysis removes its stored prefixes.
- `RecoveryDecodeEngine` uses the pinned FFmpeg libraries to strictly decode
  selected AAC/ADTS and H.264 Annex B candidates in the isolated worker. It
  saves counters and the first failure with the candidate and preserves its
  exact encoded byte range for export.
- **Rebuild MP4 container** uses the same descriptor-based worker to copy
  supported packets from an owned MP4 range into a fresh playable candidate.
  The worker can finalize a prefix after source packet damage. The analysis
  retains the attempted range and packet outcome while the user saves the MP4.
- **Recover H.264 from MP4 payload** follows the reference MP4 sample tables
  to a unique AVC configuration. It reads a selected contiguous payload run
  from the damaged file, checks slice parameter-set IDs and requires an IDR
  anchor. The bounded worker writes an Annex B derivative to a separate
  descriptor. The ZIP pairs it with the source offsets, reference configuration
  hash and strict FFmpeg decode observation.
- **Search for H.264 across gaps** uses `AvcSliceCarve` to search for IDR and
  subsequent AVC slices with four-byte lengths. Each new span starts at a first
  macroblock of zero. The worker checks PPS identity and rejects illegal escape
  sequences. The scan covers up to 64 MiB with at most 96,000 probes, 128 MiB
  of full-unit checks, 24,000 units of up to 4 MiB each and 4,096 spans.
  Skipped bytes remain unclassified. The report separates them from unsearched
  bytes when the budget expires. Spans describe the raw Annex B derivative,
  where four-byte lengths become four-byte start codes.
- Both reference AVC modes use `RecoveryAvcExport` to stage raw video, the
  provenance report and, when available, `estimated-timing.mp4`. The worker
  tracks display order during strict decoding. `recovery-remux.c` writes
  fresh sample tables at a constant rate from the decoder or a user override.
  The export reports timing failure separately from decoding. This timeline
  closes gaps and provides no original audio or timestamps.
- `FragmentCarve` finds `moof` anchors without relying on the top-level box
  chain. The scanner validates `tfhd` and `trun` addressing and sample extents.
  It records up to 256 accepted pairs from a 64 MiB range and reports scan
  limits and rejected anchors. `RecoveryCarveExport` stages an MP4 and source
  map together. It preserves the fragments' order and stored timing. An
  incomplete `mdat` may be shortened to its surviving samples when every
  referenced sample is intact. A fragment with missing sample bytes is skipped.
  The scanner requires moof-relative bases and sample sizes in `tfhd` or `trun`.
- The runtime lab compiles the production worker sources and checks actual
  descriptor/UID behavior with a truncated mdat fixture.

## Reproduce

Run the host checks with a JDK, FFmpeg and Python 3. The media fixtures are
generated locally. The structural test also uses a sparse file with a box
after the 5 GiB boundary. The NIST disk image stays outside the repository.

```sh
bash scripts/test-glass-recover.sh
bash scripts/build-recovery-decode.sh host
bash scripts/test-recovery-decode.sh
bash scripts/test.sh
bash scripts/test-nist-recovery.sh /path/to/L0_Video.dd.bz2 /new/results-directory
```

The NIST input used for the regression has SHA-256
`91f4bc9c1a7fafdc82088a1c08a457bbfb7a9df6aa520d066054ae20b2502b50`.
The [existing corpus README](../tests/fixtures/nist/README.md) documents acquisition
and scoring. The rerun covers the existing host-native archive, carving and ZIP
pipeline. It does not score the new fragment or ADTS engines on NIST.

Before changing transport, inspect the source and worker workflows and the
existing [runtime verifier](../runtime-worker/README.md). Main at the branch
base passed source checks. Its latest API 35 isolated-worker job failed inside
the emulator-runner step because the existing clipboard fixture did not obtain
window focus. API 26 passed.

## Next implementation order

1. Recover AAC sample boundaries alongside the new interleaved AVC search.
   Preserve surviving timing metadata, support alternative timelines and
   isolate damaged groups of pictures so later IDRs can decode independently.
   Audit the remaining Untrunc licensing and internal ABI surface
   before packaging it. Compare repaired outputs with independent decode
   oracles.
2. Extend resumable trials to the native decode and repair strategies. Hash
   snapshots and parameter sets, publish results atomically, retain partial
   outputs and errors, and support candidate exclusion and prioritization.
3. Expand fragment and elementary stream recovery to reference-free AVC/HEVC
   and damaged relative/absolute sample tables before widening the format
   matrix. Preserve alternative offsets/timelines. Treat decoder concealment as
   distinct from independently recovered pixels and synthetic restoration.
4. Compare strict and relaxed decoding on a generated corruption matrix and
   additional CFReDS cases. Run Android CI and the ARM64 device pass for SAF,
   handoff, cancellation, storage and configuration changes before release.

## Verification at this milestone

The focused recovery checks, `scripts/test.sh` and `scripts/test-native.sh`
passed locally. The fresh NIST score report has SHA-256
`74da85e197827e50f44b4c1dd2603299b01012c68c82b7fdd2dad730d28a744e`.
The workbench accepts regular SAF document selection. Folder intake, Android
device verification of process-death recovery, and fully decoded in-app
quality comparison remain on the checklist. The first branch CI run passed
the host media gate and stopped the APK build job at the AAPT2 resource
fixture step because a dependency download returned HTTP 429. The AAPT2 fixture
step passed independently in this workspace.

## Native engine investigation

The existing MPV source lock includes FFmpeg
`094a2f8a2a5e7fa64736e067de224ce28fdf5979`. The existing runtime uses
`--enable-gpl --enable-version3`. The player enables the MOV muxer and omits the MP4 muxer. Recovery now
builds its own restricted static libraries from that pinned source for Android
and host JNI. The build checks component availability and hides FFmpeg symbols
from the dynamically loaded player libraries.
The adapter restricts demuxing, source reads and secondary protocol access.
See [MPV source and runtime notes](../media-engine/README.md).

Inspected the Untrunc fork at `80844ce6412488331c51c1a831cb6ca0ee073dde`.
The downloaded source archive SHA-256 is
`7c836a795778e520050908c54fda6574994a40a5fc7a60c8f71d044f1c64d1e1`.
The COPYING file supplies GPLv2 text. The sampled core and AtomicParsley
headers permit version 2 or later. A packaging change still requires a complete
file-level licensing audit. The native file layer opens by path, its MP4
probe passes a filename directly to `avformat_open_input`, and recovery calls
`exit` on some branches. `ff_internal.h` casts the public codec record to a
private `FFCodec` layout. The selected FFmpeg 63.13.100 header splits the first
29 internal bits across several fields. Comparing those declarations alone
cannot establish ABI compatibility. A port needs descriptor-based I/O and
explicit error returns before embedding this implementation. The Java AVC
payload recovery and existing public libav calls package independent code.
[Untrunc source](https://github.com/anthwlock/untrunc/tree/80844ce6412488331c51c1a831cb6ca0ee073dde)

## ARM64 test candidate and comparison

The build at `b9e1f3887524b3e6174d2e3f734be3a983da2ef3` passed Android and
host CI and both x86 worker runtime jobs (API 26 and 35). The downloaded ARM64
debug-signed APK matches the CI SHA-256
`aa39ca6cceba5bdda0945f22c9ee753bcf1e3faa618ee2872e4003dabc33af8b`.
The CI signer is the Android debug key. Physical ARM64 device and release-signing
acceptance remain pending.
[APK artifact](https://github.com/sperglord8008s/GlassDigestor/actions/runs/47750664295/artifacts/16030975308)
· [worker runtime](https://github.com/sperglord8008s/GlassDigestor/actions/runs/47750664293)

Compare recovered derivatives from controlled fixtures against a known original:

```sh
python3 scripts/compare-recovery-video.py original.mp4 trial-1.mp4 trial-2.mp4 > comparison.json
```

The host tool counts exact decoded frame hash matches with multiplicity, matches
at the same timestamp, and decoded order. Frame and time bounds, decode failures
and geometry mismatches are recorded. This covers the first video stream in
strict decode mode. Audio, frame regions, relaxed decode and Android integration
remain open.
