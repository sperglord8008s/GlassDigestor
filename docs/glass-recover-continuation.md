# Glass Recover continuation

Work from `feature/glass-recover`, based on `main` at `2209322e`. Keep
the application ID `org.diemobile` and release APK identities. The original
[design contract](glass-recover-design.md), [checklist](glass-recover-checklist.md)
and [capability matrix](glass-recover-capabilities.md) define the remaining work.

## Implementation map

- `app/src/main/java/org/diemobile/recovery/` contains Android-independent
  FileChannel-based scan, ranking and derivative-copy implementations.
- `RecoveryProbe` translates the results to JSON in `BinaryWorkerService`.
  The activity uses `BinaryWorkerClient` for the two recovery strategies and MPV.
- `RecoveryActivity` owns SAF pickers, read-only private snapshots, analysis and
  manual tools. It uses `PreparedExport` and hands private snapshots to Gallerize.
- `RecoveryCheckpoint` commits the latest complete report and private SAF handles
  in Android's no-backup directory. No source bytes live in the checkpoint.
  Resume acquires fresh snapshots and validates sizes and SHA-256 before publishing.
  A revoked grant or changed source refuses resumption. ADTS can continue at the
  prior deadline or run-limit boundary. The active report retains each scan page.
- The runtime lab compiles the production worker sources and checks actual
  descriptor/UID behavior with a truncated mdat fixture.

## Reproduce

Run the host checks with a JDK, FFmpeg and Python 3. The media fixtures are
generated locally. The structural test also uses a sparse file with a box
after the 5 GiB boundary. The NIST disk image stays outside the repository.

```sh
bash scripts/test-glass-recover.sh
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
the emulator-runner step. API 26 passed. Remote job logs were inaccessible
during inspection, so the API 35 failure cause is unresolved.

## Next implementation order

1. Verify the descriptor-based production worker and Activity against Android
   CI and a real ARM64 device. Exercise SAF identity, handoff, cancellation,
   storage and configuration changes. Extend the existing completed-analysis
   checkpoint to durable, report-linked partial outcomes for expensive strategies.
2. Audit exact FFmpeg and Untrunc upstream commits, licenses, options and native
   packaging. Build a descriptor-based libav bridge with explicit demuxers,
   disabled external protocols, output budgets and bounded decoder diagnostics.
   Verify decoded outputs and source ranges against independent FFmpeg oracles.
3. Put each recovery strategy behind a resumable, durable trial scheduler. Hash
   snapshots and parameter sets, publish results atomically, retain partial
   outputs and errors, and support candidate exclusion and prioritization.
4. Expand fragment and elementary stream recovery to reference-free AVC/HEVC
   and damaged relative/absolute sample tables before widening the format
   matrix. Preserve alternative offsets/timelines. Treat decoder concealment as
   distinct from independently recovered pixels and synthetic restoration.
5. Compare strict and relaxed decoding on a generated corruption matrix and
   additional CFReDS cases. Keep ARM64/SAF/runtime verification distinct from
   host results and require reproducible open-source packaging before release.

## Verification at this milestone

The focused recovery checks, `scripts/test.sh` and `scripts/test-native.sh`
passed locally. The fresh NIST score report has SHA-256
`74da85e197827e50f44b4c1dd2603299b01012c68c82b7fdd2dad730d28a744e`.
The workbench accepts regular SAF document selection. Folder intake, Android
device verification of process-death recovery, and fully decoded in-app
quality comparison remain on the checklist. The first branch CI run passed
the host media gate and stopped the APK build job at the AAPT2 resource
fixture step. The AAPT2 fixture step passed independently in this workspace.
