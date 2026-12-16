// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import org.json.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Descriptor-only isolated UID. It never receives an input/output filesystem path. */
public final class BinaryWorkerService extends Service {
    static final int RUN = 1, CANCEL = 2, PAUSE_RECOVERY = 3;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ActiveRequest activeRequest;
    private boolean isolated;
    private Messenger messenger;
    private DescriptorInspector descriptorInspector = BinaryWorkerService::inspectDescriptor;

    static final class ActiveRequest {
        final String token;
        final boolean pausable;
        volatile boolean paused;

        ActiveRequest(String token, String engine, boolean pauseRequested) {
            this.token = token;
            pausable = engine.equals("recovery-adts") || engine.equals("recovery-avc");
            paused = pausable && pauseRequested;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        isolated = android.os.Process.myUid() != getApplicationInfo().uid;
        messenger =
                new Messenger(
                        new Handler(
                                Looper.getMainLooper(),
                                message -> {
                                    Bundle data = message.getData();
                                    String token = messageString(data, "token", null);
                                    boolean ownsRequest = isolated && activeRequest != null
                                            && activeRequest.token.equals(token);
                                    if (message.what == CANCEL) {
                                        if (ownsRequest)
                                            android.os.Process.killProcess(
                                                    android.os.Process.myPid());
                                        return true;
                                    }
                                    if (message.what == PAUSE_RECOVERY) {
                                        if (ownsRequest && activeRequest.pausable) activeRequest.paused = true;
                                        return true;
                                    }
                                    if (message.what != RUN) return false;
                                    ParcelFileDescriptor[] descriptors =
                                            new ParcelFileDescriptor[5];
                                    String[] keys = {"input", "output", "payload", "raster", "reference"};
                                    boolean malformed = false;
                                    for (int i = 0; i < keys.length; i++) {
                                        try {
                                            Object value = data.get(keys[i]);
                                            if (value == null
                                                    || value instanceof ParcelFileDescriptor)
                                                descriptors[i] = (ParcelFileDescriptor) value;
                                            else malformed = true;
                                        } catch (RuntimeException invalidDescriptor) {
                                            malformed = true;
                                        }
                                    }
                                    ParcelFileDescriptor input = descriptors[0],
                                            output = descriptors[1],
                                            payload = descriptors[2],
                                            raster = descriptors[3],
                                            reference = descriptors[4];
                                    if (malformed
                                            || input == null
                                            || output == null
                                            || token == null) {
                                        closeRequest(input, output, payload, raster, reference);
                                        return true;
                                    }
                                    // Even a rejection is a write. An unsafe reply descriptor must
                                    // never reach error serialization or change the active token.
                                    if (!reportChannelSafe(input, output, payload, raster, reference)) {
                                        closeRequest(input, output, payload, raster, reference);
                                        return true;
                                    }
                                    String engine = messageString(data, "engine", "binwalk");
                                    if (engine == null) {
                                        closeRequest(input, output, payload, raster, reference);
                                        return true;
                                    }
                                    boolean remux = engine.equals(RecoveryDecodeEngine.REMUX_WORKER)
                                            || engine.equals(RecoveryDecodeEngine.TIMED_AVC_WORKER);
                                    boolean avcPayload = engine.equals(RecoveryProbe.AVC_PAYLOAD_WORKER);
                                    if ((remux || avcPayload) && !isReportPipe(output)) {
                                        closeRequest(input, output, payload, raster, reference);
                                        return true;
                                    }
                                    String rejection =
                                            !isolated
                                                    ? "The binary worker does not have an isolated"
                                                            + " UID; in-process fallback is"
                                                            + " prohibited"
                                                    : !engine.equals("binwalk")
                                                                    && !engine.equals("photorec")
                                                                    && !engine.equals("mpv")
                                                                    && !engine.equals("mpv-frame")
                                                                    && !engine.equals("resources")
                                                                    && !engine.equals("hashes")
                                                                    && !engine.equals("archive")
                                                                    && !engine.equals("recovery")
                                                                    && !engine.equals("recovery-adts")
                                                                    && !engine.equals("recovery-avc")
                                                                    && !engine.equals(RecoveryProbe.CARVE_WORKER)
                                                                    && !remux
                                                                    && !avcPayload
                                                                    && !engine.equals(RecoveryDecodeEngine.WORKER)
                                                            ? "Unsupported worker engine"
                                                            : activeRequest != null
                                                                    ? "Binary worker is already"
                                                                            + " serving another"
                                                                            + " request"
                                                                    : null;
                                    boolean archive = engine.equals("archive");
                                    int member = data.getInt("member", -1);
                                    int fpsOverride = data.getInt("fpsOverride", 0);
                                    boolean expectsPayload = remux || avcPayload || (archive && member >= 0);
                                    if (rejection == null && (expectsPayload != (payload != null)
                                            || avcPayload != (reference != null) || (archive && member < -1)))
                                        rejection = "Unexpected or missing worker payload descriptor";
                                    int maximumDimensionPixels =
                                            engine.equals("mpv-frame")
                                                            && data.get("maximumDimensionPixels")
                                                                    instanceof Integer
                                                    ? (Integer) data.get("maximumDimensionPixels")
                                                    : 0;
                                    if (rejection == null) {
                                        try {
                                            if (engine.equals("mpv-frame")) {
                                                maximumDimensionPixels = frameMaximum(data);
                                                if (raster == null
                                                        || payload != null
                                                        || data.getInt("member", -1) != -1
                                                        || data.getLong("offset", 0) != 0
                                                        || data.getLong("length", -1)
                                                                != input.getStatSize())
                                                    throw new IOException(
                                                            "MPV frame requires one whole input and"
                                                                + " a separate raster descriptor");
                                                validateFrameDescriptors(input, raster, output);
                                            } else if (raster != null
                                                    || data.containsKey("maximumDimensionPixels")) {
                                                throw new IOException(
                                                        "Unexpected MPV frame descriptor or"
                                                                + " dimension parameter");
                                            }
                                        } catch (IOException invalidFrame) {
                                            rejection = invalidFrame.getMessage();
                                        }
                                    }
                                    AnalysisTimeLimits.Request limits = null;
                                    try {
                                        limits = AnalysisTimeLimits.fromMessage(data, engine);
                                    } catch (IOException invalidLimits) {
                                        if (rejection == null)
                                            rejection = invalidLimits.getMessage();
                                    }
                                    AnalysisTimeLimits.Request requestLimits = limits;
                                    // A rejected second client must not queue behind a slow first
                                    // job.
                                    // Its small error envelope fits a fresh pipe and needs no
                                    // native call.
                                    long offset = data.getLong("offset", 0),
                                            length = data.getLong("length", -1);
                                    int frameMaximum = maximumDimensionPixels;
                                    ActiveRequest request = new ActiveRequest(token, engine,
                                            data.getBoolean("pauseRequested"));
                                    if (rejection != null) {
                                        execute(request, input, output, payload, raster, reference,
                                                engine, offset, length, member, fpsOverride,
                                                frameMaximum, requestLimits, rejection);
                                    } else {
                                        activeRequest = request;
                                        worker.execute(() -> execute(request, input, output, payload,
                                                raster, reference, engine, offset, length, member,
                                                fpsOverride, frameMaximum, requestLimits, null));
                                    }
                                    return true;
                                }));
    }

    private void execute(
            ActiveRequest request,
            ParcelFileDescriptor input,
            ParcelFileDescriptor output,
            ParcelFileDescriptor payload,
            ParcelFileDescriptor raster,
            ParcelFileDescriptor reference,
            String engine,
            long offset,
            long length,
            int member,
            int fpsOverride,
            int maximumDimensionPixels,
            AnalysisTimeLimits.Request limits,
            String rejection) {
        // No report try-with-resource may signal EOF before the main-owned slot is released.
        // This local is then retained strongly by the single completion callback.
        Closeable report = output;
        try (ParcelFileDescriptor source = input;
                ParcelFileDescriptor destination = payload;
                ParcelFileDescriptor referenceFd = reference;
                ParcelFileDescriptor pixels = raster) {
            if (!reportChannelSafe(source, output, destination, pixels, referenceFd)) return;
            String result;
            try {
                if (rejection != null) throw new IOException(rejection);
                if (engine.equals("archive")) {
                    if (!ArchiveEngine.AVAILABLE)
                        throw new IOException(
                                "Archive native library unavailable: " + ArchiveEngine.ERROR);
                    result =
                            member < 0
                                    ? ArchiveEngine.inspectFd(source.getFd(), offset, length)
                                    : ArchiveEngine.extractFd(
                                            source.getFd(),
                                            destination.getFd(),
                                            offset,
                                            length,
                                            member);
                } else if (engine.equals(RecoveryProbe.AVC_PAYLOAD_WORKER)) {
                    if (member < 0 || member > 3) throw new IOException("Invalid AVC recovery mode");
                    result = recoverAvcPayload(source, referenceFd, destination, offset, length, member);
                } else if (engine.equals(RecoveryDecodeEngine.TIMED_AVC_WORKER)) {
                    if (offset != 0 || source.getStatSize() != length)
                        throw new IOException("Timed AVC input must be a complete private derivative");
                    if (!RecoveryDecodeEngine.AVAILABLE)
                        throw new IOException("FFmpeg AVC rebuild unavailable: " + RecoveryDecodeEngine.ERROR);
                    result = RecoveryDecodeEngine.timedAvcFd(source.getFd(), destination.getFd(), length,
                            member, fpsOverride);
                } else if (engine.equals(RecoveryDecodeEngine.REMUX_WORKER)) {
                    if (!RecoveryDecodeEngine.AVAILABLE)
                        throw new IOException("FFmpeg MP4 rebuild unavailable: " + RecoveryDecodeEngine.ERROR);
                    result = RecoveryDecodeEngine.remuxMp4Fd(source.getFd(), destination.getFd(), offset, length);
                } else if (engine.equals(RecoveryDecodeEngine.WORKER)) {
                    if (member != 0 && member != 1) throw new IOException("Unsupported recovery decoder");
                    if (!RecoveryDecodeEngine.AVAILABLE)
                        throw new IOException("FFmpeg recovery decoder unavailable: " + RecoveryDecodeEngine.ERROR);
                    result = RecoveryDecodeEngine.decodeFd(source.getFd(), offset, length, member == 0);
                } else if (engine.equals("recovery") || engine.equals("recovery-adts")
                        || engine.equals("recovery-avc") || engine.equals(RecoveryProbe.CARVE_WORKER)) {
                    long deadline = SystemClock.elapsedRealtime() + 25000;
                    try (ParcelFileDescriptor.AutoCloseInputStream reader =
                            new ParcelFileDescriptor.AutoCloseInputStream(
                                    ParcelFileDescriptor.dup(source.getFileDescriptor()))) {
                        switch (engine) {
                            case "recovery-adts":
                                result = RecoveryProbe.adts(reader.getChannel(), offset, length, member,
                                        () -> request.paused || SystemClock.elapsedRealtime() > deadline);
                                break;
                            case "recovery-avc":
                                result = RecoveryProbe.avc(reader.getChannel(), offset, length,
                                        () -> request.paused || SystemClock.elapsedRealtime() > deadline);
                                break;
                            case RecoveryProbe.CARVE_WORKER:
                                result = RecoveryProbe.fragments(reader.getChannel(), offset, length,
                                        () -> SystemClock.elapsedRealtime() > deadline);
                                break;
                            default:
                                result = RecoveryProbe.scan(reader.getChannel(), member,
                                        () -> SystemClock.elapsedRealtime() > deadline);
                                break;
                        }
                    }
                } else if (engine.equals("photorec")) {
                    if (!PhotoRecEngine.AVAILABLE)
                        throw new IOException(
                                "PhotoRec native library unavailable: " + PhotoRecEngine.ERROR);
                    result = PhotoRecEngine.scanFd(source.getFd());
                } else if (engine.equals("hashes")) {
                    if (!HashEngine.AVAILABLE)
                        throw new IOException(
                                "Native whole-file hash engine unavailable: " + HashEngine.ERROR);
                    result = HashEngine.scanFd(source.getFd());
                } else if (engine.equals("resources")) {
                    long deadline = SystemClock.elapsedRealtime() + 25000;
                    try (InputStream reader =
                            new ParcelFileDescriptor.AutoCloseInputStream(
                                    ParcelFileDescriptor.dup(source.getFileDescriptor()))) {
                        result =
                                AndroidResourceProbe.scan(
                                        reader,
                                        source.getStatSize(),
                                        () ->
                                                Thread.currentThread().isInterrupted()
                                                        || SystemClock.elapsedRealtime()
                                                                > deadline);
                    }
                } else if (engine.equals("mpv") || engine.equals("mpv-frame")) {
                    if (!MpvEngine.AVAILABLE)
                        throw new IOException("MPV native library unavailable: " + MpvEngine.ERROR);
                    result =
                            engine.equals("mpv-frame")
                                    ? MpvEngine.captureFd(
                                            source.getFd(), pixels.getFd(), maximumDimensionPixels)
                                    : MpvEngine.scanFd(source.getFd());
                } else {
                    if (!BinwalkEngine.AVAILABLE)
                        throw new IOException(
                                "Binwalk native library unavailable: " + BinwalkEngine.ERROR);
                    result =
                            BinwalkEngine.scanFdWithDeadline(
                                    source.getFd(), limits.analysisDeadlineMs);
                }
                if (result == null)
                    throw new IOException("Native parser returned no complete report");
            } catch (Exception | LinkageError failure) {
                result =
                        new JSONObject()
                                .put("ok", false)
                                .put("error", failure.toString())
                                .toString();
            }
            // This stays outside the parser-error catch: a channel failure cannot itself be
            // serialized into the descriptor it rejected. Recheck after native work as well.
            if (!reportChannelSafe(source, output, destination, pixels, referenceFd)) return;
            OutputStream target = new ParcelFileDescriptor.AutoCloseOutputStream(output);
            report = target;
            target.write(
                    ("{\"workerUid\":"
                                    + android.os.Process.myUid()
                                    + ",\"applicationUid\":"
                                    + getApplicationInfo().uid
                                    + ",\"isolatedUid\":"
                                    + isolated
                                    + ",\"engine\":"
                                    + JSONObject.quote(engine)
                                    + (engine.equals("mpv-frame")
                                            ? ",\"requestToken\":"
                                                    + JSONObject.quote(request.token)
                                                    + ",\"maximumDimensionPixels\":"
                                                    + maximumDimensionPixels
                                            : "")
                                    + (limits == null
                                            ? ""
                                            : ",\"analysisDeadlineMs\":"
                                                    + limits.analysisDeadlineMs
                                                    + ",\"requestDeadlineMs\":"
                                                    + limits.requestDeadlineMs)
                                    + ",\"report\":")
                            .getBytes(StandardCharsets.UTF_8));
            target.write(result.getBytes(StandardCharsets.UTF_8));
            target.write('}');
        } catch (Exception ignored) {
            /* Pipe closure/crash is an explicit incomplete-report failure in the caller. */
        } finally {
            finishReport(rejection == null ? request : null, report);
        }
    }

    /**
     * Data cleanup precedes this call; accepted ownership retires before the report signals EOF.
     */
    void finishReport(ActiveRequest owner, Closeable report) {
        Runnable closeReport =
                () -> {
                    try {
                        report.close();
                    } catch (IOException ignored) {
                        // Report closure is terminal; a broken channel cannot carry another
                        // diagnostic.
                    }
                };
        if (owner == null) {
            // In particular, a rejected caller reusing the active token never owns its release.
            closeReport.run();
            return;
        }
        Runnable releaseAndClose =
                () -> {
                    if (owner == activeRequest) activeRequest = null;
                    closeReport.run();
                };
        if (Looper.myLooper() == Looper.getMainLooper()) releaseAndClose.run();
        else if (!new Handler(Looper.getMainLooper()).post(releaseAndClose)) {
            // A quitting main looper cannot dispatch a later RUN. Do not leak its retained FD.
            closeReport.run();
        }
    }

    private static boolean isReportPipe(ParcelFileDescriptor descriptor) {
        try {
            return OsConstants.S_ISFIFO(Os.fstat(descriptor.getFileDescriptor()).st_mode);
        } catch (ErrnoException failure) {
            return false;
        }
    }

    private static String recoverAvcPayload(ParcelFileDescriptor source, ParcelFileDescriptor reference,
            ParcelFileDescriptor destination, long offset, long length, int mode) throws Exception {
        FileDescriptor output = destination.getFileDescriptor();
        StructStat sourceInfo = regularInput(source), referenceInfo = regularInput(reference);
        StructStat outputInfo = Os.fstat(output);
        // The client opens read-only inputs and a write-only destination. Use only
        // read operations on the inputs and refuse any destination that aliases them.
        if (!OsConstants.S_ISREG(outputInfo.st_mode) || outputInfo.st_size != 0
                || Os.lseek(output, 0, OsConstants.SEEK_CUR) != 0
                || aliases(outputInfo, sourceInfo) || aliases(outputInfo, referenceInfo))
            throw new IOException("AVC recovery output must be a separate empty regular file");
        long deadline = SystemClock.elapsedRealtime() + 25000;
        try (ParcelFileDescriptor.AutoCloseInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                        ParcelFileDescriptor.dup(source.getFileDescriptor()));
                ParcelFileDescriptor.AutoCloseInputStream ref = new ParcelFileDescriptor.AutoCloseInputStream(
                        ParcelFileDescriptor.dup(reference.getFileDescriptor()));
                OutputStream sink = new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(output))) {
            return RecoveryProbe.avcPayload(input.getChannel(), ref.getChannel(), sink, offset, length,
                    (mode & 1) != 0, (mode & 2) != 0,
                    () -> SystemClock.elapsedRealtime() >= deadline);
        }
    }

    private static StructStat regularInput(ParcelFileDescriptor descriptor) throws Exception {
        StructStat info = Os.fstat(descriptor.getFileDescriptor());
        if (!OsConstants.S_ISREG(info.st_mode))
            throw new IOException("AVC recovery input must be a regular file");
        return info;
    }

    private static boolean aliases(StructStat a, StructStat b) {
        return a.st_dev == b.st_dev && a.st_ino == b.st_ino;
    }

    private static void close(ParcelFileDescriptor value) {
        if (value != null)
            try {
                value.close();
            } catch (IOException ignored) {
            }
    }

    private static String messageString(Bundle message, String key, String fallback) {
        try {
            Object value = message.get(key);
            return value == null ? fallback : value instanceof String ? (String) value : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static void closeRequest(
            ParcelFileDescriptor input,
            ParcelFileDescriptor output,
            ParcelFileDescriptor payload,
            ParcelFileDescriptor raster,
            ParcelFileDescriptor reference) {
        close(input);
        close(output);
        close(payload);
        close(raster);
        close(reference);
    }

    static final class DescriptorFacts {
        final StructStat stat;
        final int flags;

        DescriptorFacts(StructStat stat, int flags) {
            this.stat = stat;
            this.flags = flags;
        }
    }

    interface DescriptorInspector {
        DescriptorFacts inspect(ParcelFileDescriptor descriptor) throws IOException;
    }

    private static int descriptorFlags(ParcelFileDescriptor descriptor) throws IOException, ErrnoException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            return Os.fcntlInt(descriptor.getFileDescriptor(), OsConstants.F_GETFL, 0);
        if (!HashEngine.AVAILABLE)
            throw new IOException("Worker descriptor checks unavailable: " + HashEngine.ERROR);
        int flags = HashEngine.descriptorFlags(descriptor.getFd());
        if (flags < 0) throw new IOException("Worker descriptor flags unavailable");
        return flags;
    }

    private static DescriptorFacts inspectDescriptor(ParcelFileDescriptor descriptor)
            throws IOException {
        try {
            return new DescriptorFacts(
                    Os.fstat(descriptor.getFileDescriptor()),
                    descriptorFlags(descriptor));
        } catch (ErrnoException | IllegalStateException invalid) {
            throw new IOException("Worker descriptor inspection failed", invalid);
        }
    }

    private boolean reportChannelSafe(
            ParcelFileDescriptor input,
            ParcelFileDescriptor output,
            ParcelFileDescriptor payload,
            ParcelFileDescriptor raster,
            ParcelFileDescriptor reference) {
        try {
            validateReportDescriptorFacts(
                    inspected(input),
                    inspected(output),
                    payload == null ? null : inspected(payload),
                    raster == null ? null : inspected(raster),
                    reference == null ? null : inspected(reference));
            return true;
        } catch (IOException | RuntimeException | LinkageError unsafe) {
            return false;
        }
    }

    private DescriptorFacts inspected(ParcelFileDescriptor descriptor) throws IOException {
        DescriptorFacts facts = descriptorInspector.inspect(descriptor);
        if (facts == null)
            throw new IOException("Worker descriptor inspection returned no identity");
        return facts;
    }

    /**
     * Kernel object identity applies to independently opened FDs and hard links, not just paths.
     */
    static void validateReportDescriptorFacts(
            DescriptorFacts input,
            DescriptorFacts output,
            DescriptorFacts... additionalData)
            throws IOException {
        if (input == null || input.stat == null || output == null || output.stat == null)
            throw new IOException("Worker reply descriptor identity is unavailable");
        int access = output.flags & OsConstants.O_ACCMODE;
        if (output.flags < 0 || (access != OsConstants.O_WRONLY && access != OsConstants.O_RDWR))
            throw new IOException("Worker reply descriptor is not writable");
        validateDataDescriptor(input, output);
        for (DescriptorFacts other : additionalData) {
            if (other != null) validateDataDescriptor(other, output);
        }
    }

    private static void validateDataDescriptor(DescriptorFacts other, DescriptorFacts output)
            throws IOException {
        if (other.stat == null || other.flags < 0 || aliases(output.stat, other.stat))
            throw new IOException("Worker reply descriptor aliases data or cannot be verified");
    }

    static int frameMaximum(Bundle message) throws IOException {
        Object value = message.get("maximumDimensionPixels");
        if (!(value instanceof Integer))
            throw new IOException("MPV frame requires an integer maximumDimensionPixels parameter");
        int maximum = (Integer) value;
        MpvFrameRunner.requireMaximum(maximum);
        return maximum;
    }

    /** Refuse aliases and stale output before loading or invoking the frame engine. */
    static void validateFrameDescriptors(
            ParcelFileDescriptor input, ParcelFileDescriptor raster, ParcelFileDescriptor report)
            throws IOException {
        try {
            StructStat source = Os.fstat(input.getFileDescriptor());
            StructStat pixels = Os.fstat(raster.getFileDescriptor());
            StructStat envelope = Os.fstat(report.getFileDescriptor());
            int sourceFlags = descriptorFlags(input);
            int pixelFlags = descriptorFlags(raster);
            validateFrameDescriptorFacts(source, sourceFlags, pixels, pixelFlags, envelope);
        } catch (ErrnoException | IllegalStateException invalid) {
            throw new IOException("MPV frame descriptor validation failed", invalid);
        }
    }

    /** Android supplies these facts; this rule does not simulate OS fstat or fcntl. */
    static void validateFrameDescriptorFacts(
            StructStat source,
            int sourceFlags,
            StructStat pixels,
            int pixelFlags,
            StructStat envelope)
            throws IOException {
        if (!OsConstants.S_ISREG(source.st_mode)
                || source.st_size <= 0
                || source.st_size > MpvFrameRunner.MAXIMUM_INPUT_BYTES
                || (sourceFlags & OsConstants.O_ACCMODE) != OsConstants.O_RDONLY
                || !OsConstants.S_ISREG(pixels.st_mode)
                || pixels.st_size != 0
                || (pixelFlags & OsConstants.O_ACCMODE) == OsConstants.O_RDONLY
                || (pixelFlags & OsConstants.O_APPEND) != 0
                || source.st_dev == pixels.st_dev && source.st_ino == pixels.st_ino
                || source.st_dev == envelope.st_dev && source.st_ino == envelope.st_ino
                || envelope.st_dev == pixels.st_dev && envelope.st_ino == pixels.st_ino)
            throw new IOException(
                    "MPV frame needs read-only bounded input and a fresh separate writable"
                            + " regular raster");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (isolated) android.os.Process.killProcess(android.os.Process.myPid());
        return false;
    }

    @Override
    public void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
