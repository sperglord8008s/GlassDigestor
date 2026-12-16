// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Owns only newly created SAF documents. Flush each manifest event as the job proceeds. */
final class RecoveryBatchFolder implements RecoveryBatch.Destination, AutoCloseable {
    interface Progress { void update(String label, int done, int total); }
    private final Context context;
    private final ContentResolver resolver;
    private final Uri root;
    private final BufferedWriter log;
    private final Progress progress;
    private final BooleanSupplier stop;
    private final Set<String> protectedIds = new HashSet<>();
    private final List<Uri> sources;
    private int current = -1;
    private Uri folder;
    private String label;
    final String name;

    RecoveryBatchFolder(Context context, Uri tree, List<Uri> sources, List<Uri> references,
            Progress progress, BooleanSupplier stop) throws Exception {
        this.context = context;
        resolver = context.getContentResolver();
        this.progress = progress;
        this.stop = stop;
        this.sources = sources;
        for (Uri source : sources) protect(source);
        for (Uri reference : references) protect(reference);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        protect(parent);
        String requested = "Glass-Recover-" + UUID.randomUUID().toString().substring(0, 8);
        root = create(parent, DocumentsContract.Document.MIME_TYPE_DIR, requested);
        name = display(root, requested);
        Uri manifest = create(root, "application/octet-stream", "manifest.jsonl");
        log = new BufferedWriter(new OutputStreamWriter(stream(manifest), StandardCharsets.UTF_8));
    }

    private String display(Uri uri, String fallback) {
        String result = RecoveryDocuments.name(context, uri);
        return result.equals("Selected document") ? fallback : result;
    }

    private String identity(Uri uri) {
        return uri.getAuthority() + "/" + DocumentsContract.getDocumentId(uri);
    }

    private void protect(Uri uri) {
        protectedIds.add(uri.toString());
        try {
            protectedIds.add(identity(uri));
        } catch (IllegalArgumentException ignored) {
            // A read-only input may be a content URI outside DocumentsContract.
        }
    }

    private Uri create(Uri parent, String mime, String name) throws Exception {
        Uri child = DocumentsContract.createDocument(resolver, parent, mime, name);
        if (child == null || !parent.getAuthority().equals(child.getAuthority())
                || protectedIds.contains(child.toString()) || protectedIds.contains(identity(child)))
            throw new IOException("Provider did not create a separate export document");
        protect(child);
        return child;
    }

    private OutputStream stream(Uri file) throws IOException {
        OutputStream out = resolver.openOutputStream(file, "w");
        if (out == null) throw new IOException("Cannot write to the selected folder");
        return out;
    }

    @Override public void record(JSONObject event) throws Exception {
        log.write(event.toString());
        log.newLine();
        log.flush();
    }

    @Override public void progress(String message, int done, int total) {
        progress.update(message, done, total);
    }

    @Override public String save(int source, String filename, File input, FileRange range) throws Exception {
        EvidenceRows.check(stop);
        if (current != source) {
            String original = RecoveryDocuments.name(context, sources.get(source))
                    .replaceAll("[^a-zA-Z0-9._-]", "_");
            String requested = "source-" + (source + 1) + "-" + original.substring(0, Math.min(original.length(), 64));
            folder = create(root, DocumentsContract.Document.MIME_TYPE_DIR, requested);
            label = display(folder, requested);
            current = source;
        }
        String extension = filename.substring(filename.lastIndexOf('.') + 1);
        Uri file = create(folder, RecoveredFiles.mime(extension), filename);
        try (OutputStream output = stream(file)) {
            RangeAnalysis.copy(input, range, output, stop);
        } catch (Exception failure) {
            try {
                if (!DocumentsContract.deleteDocument(resolver, file))
                    failure.addSuppressed(new IOException("Provider left an incomplete export"));
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        return label + "/" + display(file, filename);
    }

    @Override public void close() throws IOException { log.close(); }
}
