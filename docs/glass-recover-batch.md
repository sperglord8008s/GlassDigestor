# Automatic recovery

Add damaged documents and optional working references in Glass Recover. Each
list accepts 64 distinct document URIs. Reopening the picker appends new
documents. A selection that would overflow the list leaves it unchanged.
**Choose export folder and recover all** opens the folder picker. Confirming
the folder starts a new job. Interactive analysis and its saved checkpoint are
independent. The automatic job always uses the current selections.

## How the job runs

The foreground service runs one batch at a time. It shows progress in Glass
Recover and posts an ongoing notification subject to Android notification
settings. Both provide cancellation. The service uses the data sync type for
local document processing. No upload or network permission is involved.

The worker analyzes each reference and hashes the full file. The batch keeps
only the observed AVC decoder configuration and supported fragmented MP4
initialization prefix. It verifies the AVC bytes against the worker digest and
parses the retained configuration again in the isolated worker. Each damaged
source is copied to a private snapshot, analyzed and processed individually.
A full input may be up to 8 GiB and must fit on the device alongside scratch
and output files. Manual analysis retains a separate shared 8 GiB budget.

The job ranks all examples using available track information. Ranking only
sets the order. With 50 readable damaged files and 50 readable examples,
all 2,500 pairs are checked, including low scores and repeated configurations.
The manifest records unavailable inputs, unsupported combinations and failed
attempts. A failed strategy leaves the other trials eligible.

| Scope | Automatic actions |
| --- | --- |
| Each source | Attempt MP4 packet copy over the first 256 MiB or the full file if smaller. Scan AAC/ADTS and H.264 Annex B in 256 MiB windows. Save candidates and attempt strict decode within the 64 MiB decoder limit. |
| Each 64 MiB window | Run PhotoRec and Binwalk and save bounded native files. Carve complete fragment pairs, including supported repairs of short media boxes. Use the source initialization if available. |
| Incomplete media boxes or missing movie metadata | Save exact observed media payloads in parts of at most 256 MiB. These are raw bytes with a `.bin` extension. |
| Each supported fragment reference | Prepend its initialization to a relocatable sequence and apply it to carved fragment windows. Each derivative is bounded to 256 MiB. |
| Each AVC reference | Try contiguous recovery at observed media payloads or the whole input when none are available, in 64 MiB windows. Four-byte lengths also enable a bytewise slice search over the entire damaged source. Keep raw H.264 and attempt strict decode and silent MP4 creation at the inferred rate. |

Windows are independent. A unit, fragment or file spanning a boundary can be
missed or shortened. Use an overlapping manual range when a boundary matters.
Partial reports and decoding cannot establish that every original frame or
packet survived. Interleaved AVC recovery skips audio. Estimated video timing
can close gaps. Ordinary remux can preserve readable audio and timing.

## Reading the output

Each run creates a fresh `Glass-Recover-…` directory. New files are grouped
by source number and a sanitized display name. Files are actual media or raw
candidates. An estimated MP4 has `estimated` in its name. Within one source,
identical SHA-256 outputs share a saved path. References with identical data
still get individual trials. A file without a decode result may be unplayable.

`manifest.jsonl` contains one JSON object per line, using one-based source and
reference indices. The plan, observed input identities, strategy reports,
source ranges, reference scores, written and duplicate files, errors and
final counts are recorded in sequence. File offsets are zero-based bytes.
Absence of a final summary indicates interrupted reporting. A write failure
for the manifest stops the job. Cancellation keeps completed files. Android
can limit background data sync time, revoke access, or stop a process. An
interrupted batch cannot yet resume automatically. Starting again creates a
new directory.

## Reproduction

Run `bash scripts/build-recovery-decode.sh host` followed by
`bash scripts/test-recovery-decode.sh`. The 50 × 50 test uses small generated
recordings with distinct metadata padding and repeated video content. It
uses the production scheduler, AVC configuration capture, both reference
methods and real FFmpeg JNI timing. Local files stand in for SAF and the
gallery call is counted separately. Further cases cover no references,
failed acquisition, a failed trial and cancellation. Android worker checks
exercise the compact reference descriptor and timed MP4 path on x86_64.
Phone storage providers, background execution and the full ARM64 flow still
need device testing.
