// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.ByteArrayOutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

public final class AnnexBRecoveryTest {
    public static void main(String[] args) throws Exception {
        byte[] original = Files.readAllBytes(Path.of(args[0]));
        Path damaged = Path.of(args[1]);
        byte[] before = Files.readAllBytes(damaged);
        try (FileChannel input = FileChannel.open(damaged)) {
            AnnexBScan.Report report = AnnexBScan.scanAvc(input, 0, input.size(), () -> false);
            check(report.stop == AnnexBScan.Stop.RANGE_END && report.runs.size() == 2);
            AnnexBScan.Run run = report.runs.get(0);
            check(run.idrUnits > 0 && run.offset == 65534 && run.length == original.length);
            check(!run.endsAtScanBoundary && report.runs.get(1).endsAtScanBoundary);
            int start = (int) run.offset;
            byte[] recovered = Arrays.copyOfRange(before, start, start + (int) run.length);
            check(Arrays.equals(recovered, original));
            Files.write(Path.of(args[2]), recovered);
            AnnexBScan.Report stopped = AnnexBScan.scanAvc(input, 16, input.size() - 16, () -> true);
            check(stopped.stop == AnnexBScan.Stop.INTERRUPTED && stopped.stopOffset == 16);
            check(Arrays.equals(before, Files.readAllBytes(damaged)));
        }
        checkResumption(original, damaged.getParent());
    }

    private static void checkResumption(byte[] original, Path directory) throws Exception {
        Path fixture = directory.resolve("annex-b-resume.bin");
        byte[] gap = new byte[32];
        Arrays.fill(gap, (byte) 0xff);
        byte[] filler = new byte[65536];
        Arrays.fill(filler, (byte) 0x55);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(gap);
        data.write(original);
        data.write(new byte[]{0, 0, 1, 0x0c});
        data.write(filler);
        byte[] delimiter = {0, 0, 1, (byte) 0xff};
        for (int i = 0; i < 512; i++) {
            data.write(delimiter);
            data.write(original);
        }
        Files.write(fixture, data.toByteArray());
        try (FileChannel input = FileChannel.open(fixture)) {
            AtomicInteger checks = new AtomicInteger();
            AnnexBScan.Report partial = AnnexBScan.scanAvc(input, 0, input.size(),
                    () -> checks.incrementAndGet() == 2);
            check(partial.stop == AnnexBScan.Stop.INTERRUPTED && partial.stopOffset == gap.length);
            check(partial.runs.size() == 1 && partial.runs.get(0).endsAtScanBoundary
                    && partial.runs.get(0).length == original.length);
            AnnexBScan.Report resumed = AnnexBScan.scanAvc(input, partial.stopOffset,
                    input.size() - partial.stopOffset, () -> false);
            check(resumed.stop == AnnexBScan.Stop.RUN_LIMIT && resumed.runs.size() == 512);
            check(resumed.runs.get(0).length == original.length + 4 + filler.length);
            AnnexBScan.Report tail = AnnexBScan.scanAvc(input, resumed.stopOffset,
                    input.size() - resumed.stopOffset, () -> false);
            check(tail.stop == AnnexBScan.Stop.RANGE_END && tail.runs.size() == 1
                    && tail.runs.get(0).length == original.length);
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected AVC candidate or source bytes");
    }
}
