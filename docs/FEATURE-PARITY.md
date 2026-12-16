# Feature parity and verification

GlassDigestor targets desktop Detect It Easy functionality, then extends it with
Android package investigation and file recovery. Implemented functionality and
verified behavior are separate: **host** means engine/JNI fixtures or Robolectric
checks; **platform** means the specifically named actual Android contracts.
Neither establishes production ARM64, full interface or real document-provider
acceptance. Partial coverage and pending work remain explicit below.

| Baseline | Verified scope | Still pending |
| --- | --- | --- |
| Published [pre-alpha.20 / code 26](https://github.com/sperglord8008s/GlassDigestor/releases/tag/v0.6.0-pre-alpha.20), source `691a4b1` | All 241 host Android cases; five source and PR jobs; combined app/laboratory assembly, lint and APK signature/offline/static alignment; all 13 actual x86 API 26/35 contracts. All 14 public assets, original CI files and 118 source-ZIP members independently audited. [Release receipt](verification/pre-alpha20-release.json), [platform receipt](verification/android-worker-runtime-691a4b1.json). | Production ARM64 handset, full UI, real SAF, actual 16 KiB runtime and full desktop parity. |
| Pre-alpha.21 development on `main` | Real host MPV pixels/SAR/video, 61 model/raster checks, earlier 274-case host suite and 31 focused cases after completion fixes; ARM64 JNI and source bundles pass. [Contract](media-still-previews.md). | See [main checks](https://github.com/sperglord8008s/GlassDigestor/actions?query=branch%3Amain) for the combined build and 19 worker contracts, including [Glass Recover](#glass-recover-workbench). Android MPV, ARM64, full UI and SAF acceptance remain open. |

The L0_Video run exports 86 actual files, including a duplicate exact AVI and
79 additional unscored exports. Original PhotoRec occurrences, ordering,
coordinates and header-acceptance counts remain intact. Only this one of the
30 catalogued CFReDS images is acquired and identity-pinned; the other 29,
fragment reconstruction and Android gallery/SAF acceptance remain unverified.
[Actual native receipt](verification/nist-L0-video-native-export.json) ·
[corpus, independent scoring and reproduction](../tests/fixtures/nist/README.md).

Current navigation and commands live in [Status](STATUS.md), the
[project map](PROJECT-MAP.md) and [continuation](continuation.md). Earlier
per-slice counts, release chronology and superseded pending claims belong to
the [archived checklist](history/feature-parity-before-pre-alpha20.md).

## Desktop scanner and binary tools

| Feature | Implemented and verified scope | Remaining gap or acceptance |
| --- | --- | --- |
| File selection, shares and rescan | Read-only owned input acquisition; SAF/share routes, captured input identity, retained parameters and Scan / Rescan. Host acquisition/lifecycle and actual-Main/native cases pass. [Ownership and reports](report-schema.md), [input budgets](input-budgets.md). | Real provider permissions, process death during acquisition/copy and production handset flows. |
| CDiE signature scanning | Primary desktop backend; deep, heuristic, aggressive, parent-format, overlay/resource/archive and tag options; original source paths, native groups and diagnostics retained. Host known-rule, stock GLIBC/source, custom-DB, filter and cache cases pass. | Complete Qt rule/heuristic equivalence and broader corpus/device verification. A match or high entropy is not a behavior or safety verdict. |
| Qt engine and script compatibility | Pinned original database is loaded; native APIs and scripts supply format-aware detections. [Upstream scope](#upstream-comparison-boundary) defines the comparison target. | Full output/API comparison is pending. Deep format-validator methods still have upstream success stubs; decompression/script/disassembler differences can change findings. |
| Other desktop detection engines | The upstream desktop inventory also includes Nauz File Detector, YARA and PEiD. | Independent engines, their databases/rule workflows and comparative fixtures are pending in Android. |
| Compatible-format selection | Automatic or a captured compatible native name resolves against each input; facts and scans share the actual selector. Host native/Main/batch cases verify restoration, stale-control refusal and unresolved reports. [Contract](scan-interpretations.md). | Arbitrary forcing, per-file batch overrides, interpretation profiles and complete Qt settings equivalence. |
| Structures and fields | CDiE DataStructs for PE/ELF/thin and selected fat Mach-O scopes; parent/storage/target coordinates, raw and typed values, flags, comments and exact native text. Host byte/Unicode/IEEE/cancellation and actual-JNI viewer cases pass. [Contract](native-structures.md). | Broader formats, exhaustive field semantics and Qt schema/output equivalence; native parser isolation. Recognition does not imply a complete format parser. |
| Memory maps | Typed default/section/segment modes where supported, overlaps, virtual-only records and unsigned preferred-VA navigation. Host native and viewer cases pass. [Contract](native-records.md). | Unsupported modes remain errors; broader fat/region semantics and handset flows. Preferred addresses do not establish a runtime ASLR base. |
| Imports, exports and symbols | Complete returned native snapshots with searchable 50-row pages, original fields and source/target links. Host ELF, rich PE32/64, thin Mach-O, ordinal/forwarder/COFF/UTF-8 and 10,000-row cases pass. [Contract](native-records.md). | Sectionless ELF/version metadata, missing native bind/fixup information, demangling, separate DWARF/PDB decoding, runtime resolution and broader Qt parity. |
| Resources and exact byte exports | Native PE/supported ELF resource rows; selected stored ranges or manually validated physical intervals stage exact bytes before the picker. Host payload, delayed-picker, source-expiry and recreation cases pass. [Contract](native-records.md). | Broader resource variants/decoding and real provider flows. A stored compressed resource range is not its decoded payload. |
| Disassembly | Typed instruction pages, native mode/syntax, physical/preferred-VA domains, manual selection, row pages and next-block continuation. Host native and Android viewer cases pass. [Contract](native-records.md). | Control-flow analysis, broader decoder/architecture coverage, symbols and complete Qt comparison; production handset behavior. |
| Read-only hex | Complete input through 4 KiB pages; physical/unsigned-VA links, byte jumps and exact selected-range actions. Host native/viewer cases pass. [Navigation](native-records.md), [preview paging](text-paging.md). | Full desktop encoding/row-width/selection-copy equivalence and handset interaction. Main's quick preview remains a separately disclosed prefix. |
| Unicode string extraction | Native extraction plus whole-input UTF-8/anchored UTF-16 and exact DEX MUTF-8 investigation; original locations and encodings remain available. Host encoding, boundary and budget fixtures pass. [String contract](string-investigation.md). | Broader legacy encodings/UTF-32, reconstructed strings and exhaustive desktop extraction equivalence. |
| Whole-file hashes | CRC32, MD4, MD5, SHA1, SHA224, SHA256, SHA384 and SHA512 with complete coverage/identity and exports; independent acquisition SHA-256 check. Host RFC/JCA/OpenSSL/descriptor cases and selected platform hash contracts pass. [Contract](hash-investigation.md). | Format/import/signing-specific and fuzzy-hash viewer parity is separate; broader production worker/handset acceptance. The original CDiE C hash report still exposes four algorithms. |
| Native entropy | Complete whole-input/eligible-region/block measurements and all 256 histogram bins; exact values/domains, explicit limits and cooperative cancellation. Independent byte/log2/IEEE, legacy-JNI and viewer cases pass. [Contract](native-entropy.md). | Native graph interaction/zoom parity, broader region/fat semantics and hard isolation. Separate byte/entropy grids have their own implemented zoom controls below. |
| Rule laboratory | Signature inventory/source, temporary editing, single-rule execution and tag filters; host source retrieval, edited-rule and filter cases pass. | Profiling UI/output, first-wrapper-only policy, desktop `--test`/`--createtest` workflows and device acceptance. Upstream timing support alone does not complete Android integration. |
| Offline custom databases | Immutable SHA-256 ZIP snapshots, native load check, activation/rollback and original-ZIP export; helpers, tag metadata and notices retained. Host import/CRC/path/persistence/native-reload cases pass. [Database boundary](#offline-database-boundary). | Real picker/restart acceptance, storage reclamation UI, complete rule correctness/licensing review and script-process isolation. |
| Saved option profiles | All 14 shared flags, tags and string minimum; named UUIDs, revision-checked atomic CRUD/apply and strict complete imports/exports. Host and actual-widget/CDiE cases pass. [Contract](scan-profiles.md). | Manual format/tool settings, full Qt settings compatibility, batch/report profile attribution and storage/power-loss/import-review recovery. |
| Document batches | Captured 1–64 document plan, serial CDiE/facts, fixed settings and per-input interpretation resolution; failed/cancelled/unstarted scopes, owned bytes and complete journals/exports retained. Host real-engine/lifecycle cases pass; schema-1 captures remain readable. [Contract](batch-scanning.md). | Directory/tree jobs, background/resumable scans, arbitrary forcing, per-file overrides, cross-batch workflows and provider/power-loss acceptance. |
| Exact byte comparison | Aligned unequal runs and tails, independent whole-input identities, side-specific byte/range links and atomic replacement; complete staged exports. Independent/random/100,000-run and actual viewer cases pass. [Contract](binary-comparison.md). | Insertion/moved-block alignment, structure/package semantics, Qt equivalence and production storage/provider behavior. |
| Captured scan-tree comparison | Original fields, ancestry and duplicate occurrence order; captured input/report/options/rule contexts, original-row links and complete exports. Host random/deep/unknown/failure and real-CDiE viewer cases pass. [Contract](scan-comparison.md). | External/cross-batch and broader semantic/report/package comparison. Failed scans retain unknown coverage. |
| Captured reports and exports | Complete immutable JSON/XML/CSV/TSV captures, original options/identities/diagnostics/unknown fields and exact UTF-16; native text remains inspectable. Host independent-parser and delayed-picker/recreation cases pass. [Schema](report-schema.md), [formats](report-formats.md). | Standalone primary plain-text export parity, Qt byte-for-byte serialization/nesting equivalence, real providers and process death during destination copy. |
| Search, paging and cross-links | Typed native and dedicated tool records retain complete scoped exports, per-field details, physical/VA actions and 64-location native-tool Back history. Host real-JNI search/paging/navigation cases pass. [Record contract](native-records.md). | Full Back history across recreation/process death, abandoned-stage cleanup and broader handset/accessibility acceptance. Explicit output limits can fail a request; paging never licenses silent record loss. |

## Android packages and system information

| Feature | Implemented and verified scope | Remaining gap or acceptance |
| --- | --- | --- |
| Installed packages and readable files | Normal-UID user/system inventory, base/split/native-library paths, labelled Explore groups, declared services and OS-permitted filesystem routes. Host API 26/28/widget/layout cases pass. [Workbench](analysis-workbench.md). | Actual PackageManager/user-profile/permission visibility and handset acceptance. Manifest declarations do not establish live service state. |
| OS Binder registrations | Immutable normal-UID `service list` capture, parsed observations separated from diagnostics/unknown lines, exact raw ranges/identities and complete exports; pinned AOSP reference. Host command-IO/parser/viewer cases pass. [Contract](binder-registry.md). | Actual OS command/UID/SELinux visibility, process death and real providers/handsets. |
| Live or privileged diagnostics | Read-only opt-in bridge is the required design boundary. | Live process/service observations and privileged file acquisition are pending; no sandbox bypass or inferred live state. |
| Platform APK summary | Selected APK metadata, declared permissions/components and signing fingerprint through Android PackageManager, with explanatory context. | Summary remains partial. Full returned signing/resource/declaration information is exposed through the separate tools below; platform acceptance/use is not inferred. |
| Compiled manifest and resources | Source-built Google binary-resources 32.5.1; fourteen tables retain original XML/string/style/configuration/entry/duplicate-map data, local ID links and exact exports. Host malformed/AAPT2/ownership/viewer cases and selected platform resource contracts pass. [Contract](android-resources-investigation.md). | Opaque overlays/staged aliases, canonical XML, framework/split resolution, production worker/device selection and broader platform acceptance. |
| DEX metadata and smali | Pinned Google dexlib2/baksmali 3.0.10; Unicode/MUTF-8, classic 035–040/041 containers, lazy tables, bytecode/debug/payload/handler/reference/caller links and actual smali. Host real-parser/viewer cases pass. [Contract](dex-investigation.md). | Compact/optimized DEX, ODEX/OAT/ART validation, inherited/framework/cross-split resolution, isolation and JADX integration. No classes are executed. |
| Exact multidex declarations | Owned APK/DEX identities and original member/entry/class/declaration indices; all duplicate/failed scopes and exact class/method/field/handle targets retained. Host real-DEX/CRC/owner/041/navigation/export cases pass. [Contract](dex-definitions.md). | Runtime loading/linking/inheritance and framework/other-split resolution; hard isolation and handset flows. |
| APK signing and certificates | AOSP apksig v1/v2/v3/v3.1/v4 signers, DER/SPKI/extensions, rotation capabilities, digests, source stamps and diagnostics; upstream v4 aggregate-status omission guarded. Host RSA/EC/DSA/rotation/stamp/negative/viewer cases pass. [Contract](apk-signing-investigation.md). | Exhaustive algorithms, API 36, split installation policy, hard isolation and real platform/handset acceptance. |
| Detached v4 `.idsig` | Explicit local selection/replacement/clear, exact identity/layout/tree/trailing-byte coverage, pair ownership and full export across recreation. Host actual v4/v4.1/mismatch/size/cancel cases pass. [Contract](apk-signing-investigation.md). | Real SAF and Android incremental installation behavior. |
| Captured base/split relationships | Owned whole-APK/manifest acquisition, exact package/version/split declarations, every dependency/type candidate and verified certificate-set comparisons; complete exports. Host AAPT2/apksig/CRC/cycle/budget/lifecycle cases pass. [Contract](package-set-investigation.md). | Archive-set import, targeting/installability/signing policy, framework/cross-split runtime resolution and actual installed paths/providers. |
| Canonical SDK/library matching | All 3,053 active LibChecker v5 matchers, 2,934 locale payloads and 123 RE2/J regex; original priorities/full-match semantics, manifest/native/component/DEX inputs and complete catalogs. Host upstream/AAPT2/viewer cases pass. [Contract](sdk-investigation.md). | Code identity/use, fingerprint/version providers, broader framework/split resolution and actual device behavior. Name matches remain associations. |
| Practical package knowledge | All 5,402 original UAD-NG occurrences/5,399 IDs, unknown fields, duplicate IDs and directed/reverse relationships; searchable original records and complete exports. Independent corpus/Unicode/numeric/ownership and viewer cases pass. [Contract](package-knowledge.md). | More sources, user overlays, version conditions, stronger package/signer correlation and transitive/runtime analysis. Source removal categories remain attributed community claims, not tested device behavior. |
| APK-to-community lookup | Exact literal package-ID handoff with independent APK/manifest/signer context, duplicate claims and complete retained exports. Host real-AAPT2/signing/ownership/lifecycle cases pass. [Contract](apk-community-context.md). | Publisher/version/device equivalence, stronger attribution and production provider/handset acceptance. |
| Offline imported Exodus | Original slash-descriptor regex search, frozen Unicode 15, required-literal prefilter and exact RE2/J verification; unsupported/short/unsearched rows and full original metadata/snapshot exports retained. Host 924 upstream-method comparisons, Unicode/differential/import/viewer cases pass. [Contract](tracker-investigation.md). | Full Python regex syntax, upstream dexdump/nested-APK equivalence, separate isolation and device performance. |

## Archives, recovery, media and previews

| Feature | Implemented and verified scope | Remaining gap or acceptance |
| --- | --- | --- |
| Classic ZIP/APK browser | Complete bounded inventory, searchable folder pages, nested Back/recreation and private acquisition with fresh directory/length/CRC/SHA-256 checks. Host malformed/stale/duplicate/cancel/lifecycle cases pass. [Contract](archive-acquisition.md). | Broader archive decoding belongs to the native browser; persistent cross-scan history and real provider/handset acceptance. |
| Native archive browser | Pinned libarchive 3.8.11 and source-built codecs; indexed duplicate-name acquisition, virtual folders/All entries, nested captures, complete source/failed-attempt reports and direct decompression actions. Host 25 inventories/37 payloads, real-JNI viewer cases and selected platform archive/cache-alias contracts pass. [Contract](native-archives.md). | Exhaustive reader/subtype coverage, passwords/arbitrary deobfuscation, XAR XML, filesystem readers and automatic recursive discovery. Production full UI/SAF and persistent all-visited/cross-Activity history remain incomplete. |
| Archive file galleries | Checked image/media/text/PDF observations, direct indexed preview/typed save and actual-file ZIP over every matching page/displayed-folder descendant; duplicate/unsafe names and acquisitions retained. Host real-libarchive/gallery/expiry/size/refusal cases pass. [Contract](archive-file-gallery.md). | Full ARM64 gallery/codecs/SAF and automatic recursive discovery into one gallery. Links/devices/directories are not materialized. |
| Binwalk signatures and carving | Actual Binwalk 3.1.1 at `26713972`, 111 signatures/251 patterns, overlapping scans, validators, rejections/unknown extents and bounded exports. Captured 1–1800-second native limit (default 120) plus 30-second worker allowance. Host Rust/JNI/FD/seam/limit cases and ARM64 compilation pass. [Contract](binwalk-investigation.md). | Production Binwalk UID/Binder transport and broader format validation. Separate 64 MiB file-sized copy and non-preemptible parser callbacks remain explicit. |
| PhotoRec whole-blob discovery | Source-built PhotoRec 7.2; all 774 catalog patterns, 581 every-byte searches and 193 explicit weak-pattern exclusions; complete indexed original occurrences and bounded stored-byte exports. Host naive-oracle/dense/FD/80/256 MiB and viewer cases plus selected platform PhotoRec contracts pass. [Contract](photorec-investigation.md). | Complete PhotoRec/JPEG Digger/file-check/rename/optional-codec coverage, fragmented/filesystem recovery and exhaustive media. Input is capped at 256 MiB; 1.25 MiB input buffers do not bound total worker/JVM memory. |
| MPEG streaming recovery | Adapter 6 separates 64 MiB data work from 8 MiB PDF reads, retains every pack row and 256 MiB aggregate bounds; generated restart/SCR=0/endpoints/truncation/ownership/forgery checks pass. Actual x86 API 26/35 verifies exact 9 MiB native recovery and 4,608 retained pack rows; actual host L0_Video exports score 6/6. [Contract](photorec-investigation.md), [receipt](verification/nist-L0-video-native-export.json). | Other corpus images, fragments, full gallery/SAF and playback remain unverified. Inner pack rows keep unknown independent sizes. |
| PDF file recovery | Native footer/linearized-size checks; positive footer retained after classified optional metadata-work exhaustion, with strict IO/deadline/scope/count refusal. Host exact >9 MiB/xref/negative cases and actual x86 complete/truncated/large-PDF recovery pass. [Contract](pdf-file-recovery.md). | Other complete-file checks, fragments, arbitrary PDFs and production ARM64/SAF. PDF rendering is a separate observation. |
| Gallerize content map | Owned input and original native captures; accepted/header-only/nested/overlap/unassigned content, strict UTF-8 gap cards, complete native/catalog exports and per-card archive/range actions. Host real-engine/ownership/80 MiB/lifecycle cases pass. [Contract](gallerize-implementation.md), [range actions](gallery-inspection-ranges.md). | Broader discovery/validation and actual handset rendering. Manual/grid intervals never become inferred native file boundaries. |
| Recovered files and actual payload ZIP | Combined PhotoRec/Binwalk Files view, direct previews/archive handoff, typed saves and all-page payload ZIP; original duplicate/unknown/overlap information retained. Host real-media, beyond-64-MiB, recreation and L0_Video exact-payload cases pass. [Contract](recovered-file-gallery.md). | Complete integrity/file checks, automatic recursive decompression, all-format rendering and production gallery/SAF. Additional NIST exports remain unscored. |
| Owned previews and origins | Independent exact bounded previews/exports with parent identities, complete original finding/current-chain packets and retained JSON Lines source exports. Host real-engine/native-archive/Unicode/mutation/expiry cases pass. [Previews](recovered-content.md), [origins](content-origins.md), [archive launches](archive-launches.md). | Main return-and-rescan, Classic ZIP and persistent all-visited/cross-Activity ancestry; real cache-pressure/process-death/provider behavior. Unknown extents remain unknown. |
| Byte/local-entropy grids | Complete streaming measurements and exact partitions, automatic/common/custom layouts through 640×640, full value/IEEE export; bounded pinch/± zoom to 512×, pan and contiguous anchor/end actions survive recreation. Independent byte/log2/partition/coordinate and widget cases pass. [Contract](gallerize-implementation.md), [controls](workbench-usability.md). | Actual handset graphics/performance, font scale and gesture/accessibility acceptance. Zoom changes presentation, not measured cells. |
| Collected metadata | Source-built metadata-extractor 2.22.0/AOSP XMP; directory/tag/error/XMP relationships, original typed values and complete streamed/binary/text exports. Host JPEG/EXIF/GPS/ICC/XMP/PNG/WAV and viewer cases pass. [Contract](metadata-investigation.md). | Broader dispatched readers, original packet-byte locations, hard isolation and handset acceptance. Returned normalized values are distinct from original packet bytes. |
| MPV codec/container inspection | Actual libmpv/FFmpeg, pinned official ARM64 runtime and corresponding sources; 53 audited getters, complete typed file/track/chapter/tag/error data and catalogs. Host real-engine/reference/ownership/viewer cases and ARM64/static packaging pass. [Contract](media-investigation.md). | MPV isolated transport/ARM64 codec runtime, broader formats, full decoding/playback, a source-build replacement for the packaged runtime. |
| Bounded MPV still previews | Platform-first image/video/archive fallback, explicit exact-range stills, source-bound observations, separate raster FD, pre-allocation display/SAR limits, strict pixels/nodes and lifecycle publication. Real host PNG/TIFF/PPM/FFV1 pixels, model and host Android cases pass; ARM64 JNI compiles. [Contract](media-still-previews.md). | Candidate integration gates; actual ARM64 MPV/isolated native transport, arbitrary codecs, full UI/SAF and playback. Timestamp is unknown and decoder-internal allocation is outside adapter limits. |
| Bounded platform media observations | Exact stored-interval descriptor input; original/null MIME, duration, geometry, rotation, bitrate and tracks; API 27+ scaled keyframes and explicit API 26 metadata-only/unavailable states. Actual x86 API 26/35 generated-media helpers pass. [Contract](gallery-media-previews.md). | Production full UI/codecs/playback and complete frame/file integrity. A preview frame does not validate the whole file. |
| PDF thumbnails and reader | Owned-input renderer, first-page gallery/archive thumbnails, bounded page geometry, Fit/Actual pixels and retained two-axis view/position. Host renderer/archive/lifecycle cases and actual x86 known red/green page pixels pass. [Contract](pdf-page-previews.md). | Renderer internal time/memory, arbitrary-document acceptance, production ARM64, full gallery UI and SAF. |
| Text/hex document previews | Full-input UTF-8/hex pages, exact Unicode seams, byte jump/Tail/history/recreation, owned ranges and complete byte exports. Independent 24 MB/161,892-page and viewer fixtures pass. [Contract](text-paging.md). | Animation/playback, broader encodings/document formats and actual provider/handset behavior. Generated text is paged rather than silently shortened. |

## Interface, isolation and release quality

| Feature | Implemented and verified scope | Remaining gap or acceptance |
| --- | --- | --- |
| Classified strings | 43 offline rules/16 overlapping categories, minimum length, live complete-scope search/count, exact spans, captured rule/context, category-specific explanations and paged occurrences/exports. Host all-rule/encoding/identity/budget and real string/DEX viewer cases pass. [Contract](string-investigation.md). | Broader databases/encodings, reconstructed strings and handset acceptance. Text observations do not prove reachability, secret validity, exploitation or malicious behavior. |
| Copy/search/English translation | Explicit whole-string/match/selection actions, exact sensitive local clipboard and encoded HTTPS handoffs to four search engines and three English-translation providers; preferences retain engines only. Host helpers/viewers and actual x86 clipboard/URI contracts pass. [Contract](text-investigation-ui.md). | External providers/browsers, selection toolbar and production ARM64 acceptance. No automatic network operation or app INTERNET permission. |
| Dense information and explanations | Shared section/identity/fact/code/prose roles, content-first File info/tool groups, compact individual/global definition controls and overflow-aware functional list/grid/detail thumbs. Host real gestures, persisted explanations and compact native-graphics layouts pass. [Presentation](content-presentation.md), [controls](workbench-usability.md). | Comprehensive per-field documentation, real handset/font-scale/screen-reader review and full workflow acceptance. Facts, raw values and failure/coverage states remain visible independently of optional help. |
| About and private diagnostics | Actual build identity/source/links/attribution; no-backup structural journal capped at 256 entries/96 KiB, safe class/method/line, copy/clear/immutable export and omission of content/paths/queries. Host UI and actual x86 storage/preferences/Bundle/Parcel contracts pass. [Contract](workbench-usability.md). | Full production handset UI and real SAF export. Operational contracts do not execute Binwalk JNI or a full watchdog wait. |
| Cancellation, limits and cache | Request-owned scan/stream cancellation, serialized native calls, cooperative structure/entropy progress/deadlines, queued-cancel/recovery and source-change cache invalidation. Host native/lifecycle and selected platform worker cancellation contracts pass. [Native limits](native-records.md), [worker laboratory](../runtime-worker/README.md). | Active scan/parser interrupt latency, non-preemptible callbacks, all crash modes and hard OS resource guarantees. Some native/provider operations must return before cancellation settles. |
| Isolated workers | Private descriptor-only integration for hashes, archives, PhotoRec, Binwalk, MPV and compiled resources. Actual x86 API 26/35 verifies selected hash/archive/PhotoRec/resource/descriptor/UID/cancellation contracts; platform media helpers run separately in the normal UID. [Laboratory](../runtime-worker/README.md). | CDiE, DEX and collected metadata migration; Binwalk/MPV production transport, wider crash/resource modes and ARM64 handset verification. The generated MPEG contract passes on actual x86 API 26/35; native MPV transport remains unverified. |
| Packaged build and provenance | GlassDigestor identity/immutable numbered checkpoints, stable `org.diemobile` install/schema namespace, source/dirty build names, pinned dependencies/notices/source bundles, CI and APK identity/signature/offline/static 16 KiB checks. Published .20 assets were independently audited. [Versioning](build-versioning.md), [platform](ci-platform.md), [F-Droid](fdroid.md). | Stable production signing, bit-reproducible signed releases, actual 16 KiB runtime, installed launcher/update flows, complete dependency/license audit and F-Droid source-build acceptance. |

## Upstream comparison boundary

The inventory is anchored to CDiE `f055daa56fd3feef1db4d6dbc187cb292de24ea9`
and Detect It Easy/database `7ef816ee64ee36b4884da6b930a11542742affb7`:
[desktop feature inventory](https://github.com/horsicq/Detect-It-Easy/blob/7ef816ee64ee36b4884da6b930a11542742affb7/README.md),
[CDiE overview](https://github.com/horsicq/CDiE/blob/f055daa56fd3feef1db4d6dbc187cb292de24ea9/README.md),
[database behavior](https://github.com/horsicq/CDiE/blob/f055daa56fd3feef1db4d6dbc187cb292de24ea9/docs/DATABASE.md)
and [native limitations](https://github.com/horsicq/CDiE/blob/f055daa56fd3feef1db4d6dbc187cb292de24ea9/docs/LIMITATIONS.md).

Format recognition, a script API, a structured viewer and full format validation
are separate capabilities. The pinned core recognizes more formats than its
complete native inspection tools parse. PE/.NET heuristics, anti-analysis,
Authenticode correlations, integrity checks, toolchain/DRM/debug/filename and
other database results require output comparison with Qt; loading the same
scripts is insufficient. One upstream comparison found an additional VMProtect
record in the Qt reference. Byte-string/UTF-16 semantics, unavailable
decompression helpers, validator stubs and incomplete instruction coverage also
remain material comparison limits.

CDiE recursive signature scanning expands ZIP-family containers within its
documented bounds; 7z/RAR/CAB/ISO member expansion and ZIP64 remain unsupported
by that scanner. Some allocation/temporary-space/member failures can skip a
member without a diagnostic. This does not describe the separate libarchive
browser, whose supported readers, bounds and acquisition failures are explicit.
Android reports disclose the scanner coverage limit rather than claiming that
the separate browser makes recursive signature scanning complete.

Automatic network database updates are deliberately absent. Local read-only,
offline investigation remains the product boundary; desktop updater network
behavior is not an Android parity target.

## Offline database boundary

Custom imports accept supported format folders at the root or beneath `db/` or
`db_custom/`; helpers, tag metadata and notices remain available. Unsupported or
nested format folders, non-script payloads, unsafe/duplicate paths, corrupt CRCs
and exceeded budgets fail visibly. Current bounds are 32 MiB compressed,
64 MiB expanded, 1 MiB per file and 10,000 entries. A native load must yield
signatures before activation; immutable prior snapshots support rollback.
Activation establishes neither every rule's correctness nor complete Qt/API
compatibility. Detailed build/test commands and current next steps stay in
[continuation](continuation.md), rather than accumulating release stories here.


## Glass Recover workbench

[Automatic recovery](glass-recover-batch.md) accepts 64 damaged documents
and 64 examples. A foreground job visits every pairing and runs standalone
strategies once per source or scan window. It exports individual files and a
streamed manifest into a new SAF folder. The host 50 × 50 fixture checked all
2,500 pairings, both reference AVC paths, duplicate outputs and cancellation.
Real SAF providers and background service lifetime need handset verification.

AAC/ADTS and H.264 Annex B candidates support bounded isolated libav software
decoding. Candidate reports keep codec output counts, selected-range coverage
and partial results with the first failure. ARM64 device verification is open.

Fragment carving can recover sample-complete fMP4 pairs across broken box
boundaries. It repairs an incomplete `mdat` header when the sample extents all
survive and exports the derivative with a physical byte map.

The MP4 rebuild action copies supported video and audio packets into a fresh
container. A damaged tail can yield a finalized prefix when the track metadata
is readable. Host fixtures verify packet hashes, timestamps and decoded frames.

The reference-assisted AVC action can recover a contiguous H.264 run even
when the damaged MP4 has lost its movie box. It records the inserted parameter
sets, exact source span and strict decode outcome with its Annex B derivative.

Four-byte length-prefixed H.264 slices can also be found across audio chunks
and damaged bytes. The ZIP includes a silent MP4 if the strict decoder can
establish a one-to-one packet and picture order and a constant rate is available.
Host fixtures recovered 138 matching decoded frames and presentation times
across three controlled recordings. Timings are estimates. Original audio,
variable frame timing, false matches and missing pictures remain open issues.

See the [implementation checklist](glass-recover-checklist.md),
[capability matrix](glass-recover-capabilities.md) and
[continuation](glass-recover-continuation.md) for the workbench on `main`.
The existing desktop parity and published release gates remain independent.
