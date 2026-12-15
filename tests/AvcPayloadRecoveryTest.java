// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.ByteArrayOutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

public final class AvcPayloadRecoveryTest {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        try (FileChannel reference = FileChannel.open(root.resolve("avcc-reference.mp4"));
                FileChannel different = FileChannel.open(root.resolve("avcc-different.mp4"));
                FileChannel damaged = FileChannel.open(root.resolve("avcc-missing-moov.mp4"))) {
            AvcReference config = AvcReference.read(reference, () -> false);
            require(config.lengthBytes == 4 && config.offset > 0, "Unexpected reference configuration");
            IsoBmffScan.Report structure = IsoBmffScan.scan(damaged, 32, () -> false);
            require(structure.mediaWithoutObservedMovieBox(), "Fixture needs missing moov");
            IsoBmffScan.Box mdat = structure.boxes.get(structure.boxes.size() - 1);
            require(mdat.type.equals("mdat"), "Fixture must end at mdat");
            long start = mdat.offset + mdat.headerSize, bytes = mdat.availableSize - mdat.headerSize;
            ByteArrayOutputStream derivative = new ByteArrayOutputStream();
            AvcSampleRecovery.Report complete = AvcSampleRecovery.recover(damaged, start, bytes, config,
                    derivative, () -> false);
            require(complete.stop == AvcSampleRecovery.Stop.RANGE_END && complete.idrUnits >= 2
                    && complete.stopOffset == start + bytes && complete.referenceBytes > 0
                    && complete.outputBytes == derivative.size(), complete.stop);
            Files.write(root.resolve("avcc-recovered.h264"), derivative.toByteArray());

            ByteArrayOutputStream prefix = new ByteArrayOutputStream();
            AvcSampleRecovery.Report truncated = AvcSampleRecovery.recover(damaged, start, bytes - 2,
                    config, prefix, () -> false);
            require(truncated.stop == AvcSampleRecovery.Stop.TRUNCATED_UNIT && truncated.idrUnits > 0
                    && truncated.units == complete.units - 1 && prefix.size() < derivative.size(), truncated.stop);
            Files.write(root.resolve("avcc-prefix.h264"), prefix.toByteArray());

            AvcSampleRecovery.Report mismatch = AvcSampleRecovery.recover(damaged, start, bytes,
                    AvcReference.read(different, () -> false), new ByteArrayOutputStream(), () -> false);
            require(mismatch.stop == AvcSampleRecovery.Stop.CONFIGURATION_MISMATCH && mismatch.idrUnits == 0,
                    mismatch.stop);
            require(damaged.position() == 0 && reference.position() == 0, "Descriptor position changed");
        }
    }

    private static void require(boolean condition, Object detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
