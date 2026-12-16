# Glass Recover implementation checklist

The [design contract](glass-recover-design.md) comes from the supplied design.
The [continuation](glass-recover-continuation.md) records reproduction and the
next implementation milestones. The [capability matrix](glass-recover-capabilities.md)
records the supported scope and validation boundaries.

## Workbench and source handling

- [x] Add a dedicated Glass Recover activity on `feature/glass-recover`.
- [x] Add up to 64 damaged documents and 64 working references with SAF.
- [x] Start automatic analysis and every supported recovery strategy from a
  single folder selection. Process every source/reference pairing and record
  rejected, unavailable and duplicate outcomes alongside the exported files.
- [x] Acquire bounded, private snapshots and hash every captured source.
- [x] Run descriptor-based structural analysis in the existing isolated worker.
- [x] Inspect physical ISO BMFF ranges, export exact ranges, and hand off to Gallerize.
- [x] Observe selected libmpv properties and order every reference with reasons.
- [x] Export complete captured analysis, scan limits, failures and provenance as JSON.
- [ ] Verify picker, lifecycle, preview, worker and export on ARM64 Android.
- [ ] Add folder acquisition, source grouping and explicit cross-file assembly.
- [ ] Add reference priority, explicit exclusions, decoder configuration identity,
  track/sample pattern compatibility, and complete timeline/stream inspection.
- [ ] Add editable derivative structures, interoperable engine parameter controls,
  defaults/resets and technical help.

## Recovery and reconstruction

- [x] Stage a fragment trial from exact relative-offset moof/mdat pairs and a
  reference initialization prefix. Include a physical provenance manifest,
  ordered batch export, explicit per-reference outcomes and exact deduplication.
- [x] Save ranked fragment outcomes and private initialization prefixes per
  trial. Resume the remaining references or export the completed subset.
- [x] Carve supported fragmented MP4 pairs across damaged box boundaries.
  Validate stored sample spans and repair a short `mdat` size only when all
  its declared samples survive. Export a derivative with physical provenance.
- [x] Search selected arbitrary bytes for compatible ADTS frame runs across gaps.
- [x] Recover exact H.264 Annex B candidates anchored by parameter sets and an
  IDR slice, retaining range-boundary uncertainty.
- [x] Run bounded strict libav software decoding on AAC/ADTS and H.264 Annex B
  candidates. Save frame and sample counts and partial outcomes with the scan.
- [x] Rebuild supported ordinary and fragmented MP4 containers by copying
  packets, and finalize a video prefix when a later packet is damaged.
- [x] Recover a contiguous length-prefixed H.264 run from a missing-`moov`
  payload using a reference AVC configuration. Record the original range,
  inserted configuration and strict decode outcome.
- [x] Search for four-byte length-prefixed AVC slices across interleaved tracks
  or unknown bytes. Keep the physical spans and skipped byte counts.
- [x] Rebuild a video-only MP4 from strictly decoded H.264 using decoder display
  order, an estimated constant frame rate and an optional user override.
- [ ] Recover AAC sample boundaries alongside AVC and measure A/V continuity.
  Preserve surviving timing tables and distinguish them from estimated times.
- [x] Reuse PhotoRec/Binwalk carving and gallery/export through Gallerize.
- [ ] Audit and pin FFmpeg and Untrunc source, component license terms and build flags.
- [ ] Integrate isolated libav* decode/remux and Untrunc repair.
- [ ] Run every selected candidate, retain failed and partial outputs, deduplicate
  equivalent outputs, and persist detailed per-trial outcomes.
- [ ] Generate indexes and sample tables, support fragment gaps/order hypotheses
  and broader container-independent AVC/HEVC, AV1, TS, AVI, EBML and audio.
- [ ] Add standalone keyframe, partial-frame, thumbnail and auxiliary track recovery.
- [ ] Add validated search grids, raw pixel hypotheses, and strategy coverage.
- [ ] Add strict/relaxed decode comparisons, offset provenance, A/V continuity,
  frame/region coverage, confidence and independent output validation.

## Reliability and acceptance

- [x] Validate starter malformed inputs, real missing-moov MP4, separately encoded
  fragment reference, and encoded ADTS/AVC with gaps, bad boundaries and truncation.
- [x] Rerun the existing native NIST CFReDS L0_Video pipeline and score exact exports.
- [ ] Verify the new worker IPC case in Android CI and test cancellation, storage
  and real provider behavior.
- [x] Atomically retain the latest completed analysis and ADTS scan boundaries.
  Reacquire and rehash damaged documents before resuming from a checkpoint.
- [x] Pause and retain AAC/ADTS and H.264 Annex B scan passes with linked
  continuation ranges and boundary uncertainty.
- [ ] Add durable trial and partial decode state, managed storage/thermal budgets
  and automatic batch resumption after process death. Automatic recovery now
  uses a foreground service and retains files as it goes.
- [ ] Expand ground-truth damage classes and score additional public fixtures.
- [ ] Run full Android/host gates and audit reproducible APK and corresponding source.
