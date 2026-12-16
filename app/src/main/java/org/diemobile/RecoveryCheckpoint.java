// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.content.ContentResolver;
import android.net.Uri;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** The latest analysis and scan boundaries. Source paths are private SAF handles. */
final class RecoveryCheckpoint {
    private static final long MAX_BYTES = 32L * 1024 * 1024;
    private static final String SCHEMA = "org.diemobile.glass-recover-checkpoint";
    private static final Object LOCK = new Object();

    final JSONObject report;
    final ArrayList<Uri> sources, references;

    private RecoveryCheckpoint(JSONObject report, ArrayList<Uri> sources, ArrayList<Uri> references) {
        this.report = report;
        this.sources = sources;
        this.references = references;
    }

    static boolean exists(File file) {
        synchronized (LOCK) {
            AtomicFile atomic = new AtomicFile(file);
            try (FileInputStream input = atomic.openRead()) {
                return true;
            } catch (IOException unavailable) {
                return false;
            }
        }
    }

    static void delete(File file) {
        synchronized (LOCK) {
            new AtomicFile(file).delete();
        }
    }

    static void write(File file, JSONObject report, List<Uri> sources, List<Uri> references,
            BooleanSupplier cancelled) throws Exception {
        JSONObject captured = new JSONObject().put("schema", SCHEMA).put("version", 1)
                .put("report", report).put("sources", locations(sources))
                .put("references", locations(references));
        synchronized (LOCK) {
            AtomicFile atomic = new AtomicFile(file);
            FileOutputStream output = atomic.startWrite();
            try {
                OutputStream limited = new OutputStream() {
                    private long remaining = MAX_BYTES;

                    @Override public void write(int value) throws IOException {
                        consume(1);
                        output.write(value);
                    }

                    @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                        consume(count);
                        output.write(bytes, offset, count);
                    }

                    private void consume(int count) throws IOException {
                        if (count > remaining) throw new IOException("Local checkpoint exceeds 32 MiB");
                        remaining -= count;
                    }
                };
                Writer writer = new BufferedWriter(new OutputStreamWriter(limited, StandardCharsets.UTF_8));
                EvidenceJson.write(writer, captured, cancelled);
                writer.flush();
                EvidenceRows.check(cancelled);
                atomic.finishWrite(output);
            } catch (Exception error) {
                atomic.failWrite(output);
                throw error;
            }
        }
    }

    static RecoveryCheckpoint read(File file, int maxSources, int maxReferences) throws Exception {
        synchronized (LOCK) {
            AtomicFile atomic = new AtomicFile(file);
            try (FileInputStream input = atomic.openRead()) {
                if (input.getChannel().size() > MAX_BYTES)
                    throw new IOException("Local checkpoint exceeds 32 MiB");
            } catch (FileNotFoundException unavailable) {
                throw new IOException("No local recovery checkpoint is available", unavailable);
            }
            JSONObject state = new JSONObject(new String(atomic.readFully(), StandardCharsets.UTF_8));
            if (!SCHEMA.equals(state.getString("schema")) || state.getInt("version") != 1)
                throw new IOException("Unrecognized recovery checkpoint");
            JSONObject report = state.getJSONObject("report");
            if (!"org.diemobile.glass-recover".equals(report.getString("schema"))
                    || report.getInt("schemaVersion") != 1)
                throw new IOException("Unrecognized recovery analysis");
            ArrayList<Uri> sources = parseLocations(state.getJSONArray("sources"), maxSources);
            ArrayList<Uri> references = parseLocations(state.getJSONArray("references"), maxReferences);
            if (sources.isEmpty() || sources.size() != report.getJSONArray("damaged").length()
                    || references.size() != report.getJSONArray("references").length())
                throw new IOException("Checkpoint document counts differ from the analysis");
            return new RecoveryCheckpoint(report, sources, references);
        }
    }

    static FileRange continuation(long sourceSize, JSONObject scan) {
        if (!scan.optBoolean("ok")) return null;
        String stop = scan.optString("stop");
        if (!stop.equals("RUN_LIMIT") && !stop.equals("INTERRUPTED")) return null;
        long begin = scan.optLong("offset", -1), bytes = scan.optLong("length", -1);
        if (begin < 0 || begin > sourceSize || bytes <= 0 || bytes > sourceSize - begin
                || bytes > FileRange.MAX_OPERATION_BYTES) return null;
        long next = scan.optLong("resumeOffset", scan.optLong("stopOffset", -1));
        long end = begin + bytes;
        return next >= begin && next < end ? new FileRange(sourceSize, next, end - next) : null;
    }

    private static JSONArray locations(List<Uri> values) {
        JSONArray locations = new JSONArray();
        for (Uri value : values) locations.put(value.toString());
        return locations;
    }

    private static ArrayList<Uri> parseLocations(JSONArray values, int maximum) throws Exception {
        if (values.length() > maximum) throw new IOException("Checkpoint document limit exceeded");
        ArrayList<Uri> locations = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            Uri uri = Uri.parse(values.getString(i));
            if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
                throw new IOException("Checkpoint input is outside SAF");
            locations.add(uri);
        }
        return locations;
    }
}
