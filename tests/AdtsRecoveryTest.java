// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

public final class AdtsRecoveryTest {
    public static void main(String[] args) throws Exception {
        byte[] original = Files.readAllBytes(Path.of(args[0]));
        Path damaged = Path.of(args[1]);
        byte[] before = Files.readAllBytes(damaged);
        try (FileChannel input = FileChannel.open(damaged)) {
            AdtsScan.Report report = AdtsScan.scan(input, 0, input.size(), 3, () -> false);
            require(report.stop == AdtsScan.Stop.RANGE_END && report.stopOffset == input.size());
            require(report.runs.size() == 2);
            AdtsScan.Run first = report.runs.get(0), second = report.runs.get(1);
            require(first.offset == 65534 && first.length == original.length);
            require(second.offset == first.offset + first.length + 19 && second.length < first.length);
            require(first.sampleRate == 48000 && first.channelConfiguration == 1);
            for (AdtsScan.Run run : report.runs) {
                int start = (int) run.offset;
                require(Arrays.equals(Arrays.copyOfRange(original, 0, (int) run.length),
                        Arrays.copyOfRange(before, start, start + (int) run.length)));
            }
            int start = (int) first.offset;
            Files.write(Path.of(args[2]), Arrays.copyOfRange(before, start, start + (int) first.length));
            require(AdtsScan.scan(input, 0, 65534, 3, () -> false).runs.isEmpty());
            require(AdtsScan.scan(input, 3, input.size() - 3, 3, () -> true).stop
                    == AdtsScan.Stop.INTERRUPTED);
            AtomicLong checks = new AtomicLong();
            AdtsScan.Report partial = AdtsScan.scan(input, first.offset, first.length, 3,
                    () -> checks.incrementAndGet() == first.frames - 1);
            require(partial.stop == AdtsScan.Stop.INTERRUPTED && partial.runs.size() == 1);
            AdtsScan.Run prefix = partial.runs.get(0);
            require(prefix.endsAtInterruption && prefix.frames == first.frames - 2);
            require(partial.stopOffset == prefix.offset + prefix.length && partial.resumeOffset == first.offset);
            require(AdtsScan.scan(input, partial.stopOffset, first.offset + first.length - partial.stopOffset,
                    3, () -> false).runs.isEmpty());
            AdtsScan.Report continued = AdtsScan.scan(input, partial.resumeOffset,
                    first.offset + first.length - partial.resumeOffset, 3, () -> false);
            require(continued.runs.size() == 1 && continued.runs.get(0).length == first.length
                    && !continued.runs.get(0).endsAtInterruption);
            require(Arrays.equals(before, Files.readAllBytes(damaged)));
        }
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Unexpected ADTS scan or source bytes");
    }
}
