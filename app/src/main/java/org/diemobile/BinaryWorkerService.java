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

    private static final class ActiveRequest {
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
                                    String token = data.getString("token");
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
                                    ParcelFileDescriptor input = data.getParcelable("input"),
                                            output = data.getParcelable("output"),
                                            payload = data.getParcelable("payload"),
                                            reference = data.getParcelable("reference");
                                    if (input == null || output == null || token == null) {
                                        close(input);
                                        close(output);
                                        close(payload);
                                        close(reference);
                                        return true;
                                    }
                                    String engine = data.getString("engine", "binwalk");
                                    boolean remux = engine.equals(RecoveryDecodeEngine.REMUX_WORKER)
                                            || engine.equals(RecoveryDecodeEngine.TIMED_AVC_WORKER);
                                    boolean avcPayload = engine.equals(RecoveryProbe.AVC_PAYLOAD_WORKER);
                                    if ((remux || avcPayload) && !isReportPipe(output)) {
                                        close(input);
                                        close(output);
                                        close(payload);
                                        close(reference);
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
                                    if (rejection != null)
                                        execute(
                                                null,
                                                input,
                                                output,
                                                payload,
                                                reference,
                                                engine,
                                                offset,
                                                length,
                                                member, fpsOverride,
                                                requestLimits,
                                                rejection);
                                    else {
                                        ActiveRequest request = new ActiveRequest(token, engine,
                                                data.getBoolean("pauseRequested"));
                                        activeRequest = request;
                                        worker.execute(
                                                () ->
                                                        execute(
                                                                request,
                                                                input,
                                                                output,
                                                                payload,
                                                                reference,
                                                                engine,
                                                                offset,
                                                                length,
                                                                member, fpsOverride,
                                                                requestLimits,
                                                                null));
                                    }
                                    return true;
                                }));
    }

    private void execute(
            ActiveRequest request,
            ParcelFileDescriptor input,
            ParcelFileDescriptor output,
            ParcelFileDescriptor payload,
            ParcelFileDescriptor reference,
            String engine,
            long offset,
            long length,
            int member, int fpsOverride,
            AnalysisTimeLimits.Request limits,
            String rejection) {
        try (ParcelFileDescriptor source = input;
                ParcelFileDescriptor destination = payload;
                ParcelFileDescriptor referenceFd = reference;
                OutputStream target = new ParcelFileDescriptor.AutoCloseOutputStream(output);
                Closeable ownership = () -> releaseRequest(request)) {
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
                } else if (engine.equals("mpv")) {
                    if (!MpvEngine.AVAILABLE)
                        throw new IOException("MPV native library unavailable: " + MpvEngine.ERROR);
                    result = MpvEngine.scanFd(source.getFd());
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
            target.write(
                    ("{\"workerUid\":"
                                    + android.os.Process.myUid()
                                    + ",\"applicationUid\":"
                                    + getApplicationInfo().uid
                                    + ",\"isolatedUid\":"
                                    + isolated
                                    + ",\"engine\":"
                                    + JSONObject.quote(engine)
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
        }
    }

    private void releaseRequest(ActiveRequest request) {
        // Queue the ownership change before closing the response pipe and waking the client.
        if (request != null) new Handler(Looper.getMainLooper()).post(() -> {
            if (request == activeRequest) activeRequest = null;
        });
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
