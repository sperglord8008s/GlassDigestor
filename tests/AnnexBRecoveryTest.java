// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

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
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected AVC candidate or source bytes");
    }
}
