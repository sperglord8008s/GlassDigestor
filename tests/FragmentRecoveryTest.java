// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;

import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class FragmentRecoveryTest {
    public static void main(String[] args) throws Exception {
        Path referencePath = Paths.get(args[0]);
        Path sourcePath = Paths.get(args[1]);
        Path invalidPath = Paths.get(args[2]);
        Path resultPath = Paths.get(args[3]);
        try (FileChannel reference = FileChannel.open(referencePath);
                FileChannel source = FileChannel.open(sourcePath);
                FileChannel invalid = FileChannel.open(invalidPath)) {
            long prefix = FragmentLayout.initializationLength(reference,
                    IsoBmffScan.scan(reference, 100, () -> false), () -> false);
            if (prefix <= 0) throw new AssertionError("Missing fragmented initialization");
            if (!FragmentLayout.isRelocatableSequence(source,
                    IsoBmffScan.scan(source, 100, () -> false), () -> false))
                throw new AssertionError("Relative fragment sequence not detected");
            if (FragmentLayout.isRelocatableSequence(invalid,
                    IsoBmffScan.scan(invalid, 100, () -> false), () -> false))
                throw new AssertionError("Unsafe base relocation admitted");
            try (java.io.OutputStream output = Files.newOutputStream(resultPath)) {
                try {
                    FragmentLayout.writeTrial(reference, reference.size(), prefix, source,
                            source.size(), output, () -> true);
                    throw new AssertionError("Cancelled copy succeeded");
                } catch (InterruptedIOException expected) {
                    if (Files.size(resultPath) != 0) throw new AssertionError("Cancelled copy wrote data");
                }
                FragmentLayout.writeTrial(reference, reference.size(), prefix, source, source.size(),
                        output, () -> false);
            }
        }
    }
}
