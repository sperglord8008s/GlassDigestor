// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** User-started local data processing. Parsers still run exclusively in the isolated worker. */
public final class RecoveryBatchService extends Service {
    private static final String CHANNEL = "glass_recover_batch";
    private static final int NOTIFICATION = 307;
    private static final String CANCEL = "org.diemobile.CANCEL_RECOVERY_BATCH";
    static volatile boolean running;
    static volatile String status = "";
    private static volatile boolean cancelled;
    private final ExecutorService tasks = Executors.newSingleThreadExecutor();
    private long lastUpdate;

    static void cancel() {
        if (running) {
            cancelled = true;
            status = "Stopping automatic recovery…";
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || CANCEL.equals(intent.getAction())) {
            if (running) cancel();
            else stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        ArrayList<Uri> sources = intent.getParcelableArrayListExtra("sources");
        ArrayList<Uri> refs = intent.getParcelableArrayListExtra("references");
        Uri tree = intent.getData();
        int limit = intent.getIntExtra("boxLimit", RecoveryProbe.DEFAULT_BOX_LIMIT);
        if (tree == null || sources == null || sources.isEmpty() || refs == null
                || sources.size() > RecoveryBatch.MAX_FILES || refs.size() > RecoveryBatch.MAX_FILES
                || limit < 1 || limit > RecoveryProbe.MAX_BOX_LIMIT) {
            status = "Automatic recovery needs a valid selection and export folder.";
            stopSelf();
            return START_NOT_STICKY;
        }
        cancelled = false;
        running = true;
        status = "Starting automatic recovery…";
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "Glass Recover jobs", NotificationManager.IMPORTANCE_LOW));
            startForeground(NOTIFICATION, notification(status, 0, 0));
            tasks.execute(() -> execute(tree, sources, refs, limit));
        } catch (RuntimeException failure) {
            status = "Could not start automatic recovery. " + failure;
            running = false;
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void execute(Uri tree, ArrayList<Uri> sources, ArrayList<Uri> refs, int limit) {
        File scratch = null;
        try {
            scratch = Files.createTempDirectory(getCacheDir().toPath(), "recover-batch-").toFile();
            RecoveryBatchEngine engine = new RecoveryBatchEngine(this, sources, refs, scratch, limit, () -> cancelled);
            try (RecoveryBatchFolder folder = new RecoveryBatchFolder(this, tree, sources, refs,
                    this::progress, () -> cancelled)) {
                JSONObject result = new RecoveryBatch(engine, folder, scratch, () -> cancelled)
                        .run(sources.size(), refs.size());
                status = "Automatic recovery " + result.getString("status") + " · "
                        + result.getInt("checkedPairs") + " of " + (sources.size() * refs.size())
                        + " pairs checked · " + result.getInt("files") + " files saved · "
                        + result.getInt("duplicates") + " duplicate results · " + result.getInt("unsuccessfulAttempts")
                        + " unsuccessful attempts · " + result.getInt("errors") + " errors. See " + folder.name + "/manifest.jsonl for details.";
            }
        } catch (Exception failure) {
            status = "Automatic recovery stopped. Completed exports remain in the selected folder. " + failure;
        } finally {
            if (scratch != null) scratch.delete();
            new android.os.Handler(getMainLooper()).post(() -> {
                running = false;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private void progress(String message, int done, int total) {
        if (cancelled) return;
        status = message + (total > 0 ? " · " + done + "/" + total + " pairs processed" : "");
        long now = SystemClock.elapsedRealtime();
        if (now - lastUpdate < 1000) return;
        lastUpdate = now;
        startForeground(NOTIFICATION, notification(status, done, total));
    }

    private Notification notification(String message, int done, int total) {
        PendingIntent show = PendingIntent.getActivity(this, 0, new Intent(this, RecoveryActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cancel = PendingIntent.getService(this, 0,
                new Intent(this, RecoveryBatchService.class).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Glass Recover").setContentText(message).setContentIntent(show)
                .setOngoing(true).setOnlyAlertOnce(true).setProgress(total, done, total == 0)
                .addAction(new Notification.Action.Builder(null, "Cancel", cancel).build()).build();
    }

    @Override public void onTimeout(int startId, int fgsType) {
        cancel();
        stopSelf();
    }

    @Override public void onDestroy() {
        if (running) cancel();
        tasks.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
