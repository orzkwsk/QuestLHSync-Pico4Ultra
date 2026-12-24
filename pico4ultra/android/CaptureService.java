package io.github.orzkwsk.questlhsync.pico;

import android.app.*;
import android.content.Intent;
import android.content.Context;
import android.util.AtomicFile;
import android.os.*;
import android.util.Base64;
import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

public final class CaptureService extends Service {
    static volatile String status = "停止中";
    static volatile boolean running;
    private LocalAdb adb;
    private boolean connected, calibrating;
    private int generation;
    private volatile boolean stopping;
    private Thread worker;
    private static final String TAG = "PicoLHSync";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void report(String s) {
        status = s;
        Log.i(TAG, s);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if ("stop".equals(intent.getAction())) {
            shutdown();
            return START_NOT_STICKY;
        }
        if (worker != null)
            return START_NOT_STICKY;
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(
            new NotificationChannel("capture", TAG, NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(
            this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(
            this, 0, new Intent(this, CaptureService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1,
            new Notification.Builder(this, "capture")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(TAG)
                .setContentText("PC接続待ち・接続中のみ光点を検出")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build());
        running = true;
        worker = new Thread(() -> capture(intent.getStringExtra("pc"), intent.getBooleanExtra("calibrate", false)), "LocalADB");
        worker.start();
        return START_NOT_STICKY;
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1;) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static boolean hasModel() {
        return !Build.MODEL.trim().isEmpty() && !Build.UNKNOWN.equals(Build.MODEL);
    }

    private static AtomicFile profile(Context context) {
        // Keep property values out of paths and separate pairs even when they contain dashes.
        String key = (hasModel() ? Build.MODEL : "device:" + Build.DEVICE) + "\0" + Build.VERSION.INCREMENTAL;
        UUID id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        return new AtomicFile(new File(context.getFilesDir(), "calibration-" + id + ".json"));
    }

    private static boolean hasPreset(Context context) {
        // Private --recording builds embed a profile for the original firmware only.
        if (!HeadOrigin.sameModel(Build.MODEL, "A9210") || !"1786140970".equals(Build.VERSION.INCREMENTAL))
            return false;
        try (InputStream in = context.getAssets().open("calibration.json")) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static boolean needsCalibration(Context context) {
        return !hasPreset(context) && !profile(context).getBaseFile().exists();
    }

    private void connect(LocalAdb local) throws Exception {
        report("内部ADBに接続中");
        local.connect();
        if (!"2000".equals(local.text("id -u")))
            throw new IllegalStateException("ADB shell 権限が必要です");
        boolean matches = hasModel()
            ? HeadOrigin.sameModel(Build.MODEL, local.text("getprop ro.product.model"))
            : Build.DEVICE.equals(local.text("getprop ro.product.device"));
        if (!matches || !Build.VERSION.INCREMENTAL.equals(local.text("getprop ro.build.version.incremental")))
            throw new IllegalStateException("ADB の機種またはビルドが端末と一致しません");
    }

    private String script(byte[] helper, boolean calibration) throws Exception {
        String hash = LocalAdb.hex(MessageDigest.getInstance("SHA-256").digest(helper));
        String path = "/data/local/tmp/picolhsync-" + UUID.randomUUID();
        return "umask 077; trap 'rm -f " + path + "' EXIT; "
            + "printf %s '" + Base64.encodeToString(helper, Base64.NO_WRAP) + "' | base64 -d > "
            + path + " && test \"$(sha256sum " + path + " | cut -d' ' -f1)\" = " + hash
            + " && chmod 700 " + path + " && " + path + (calibration ? " --calibrate" : "");
    }

    private byte[] loadProfile(byte[] helper, boolean allowed) throws Exception {
        if (hasPreset(this))
            return asset("calibration.json");
        AtomicFile file = profile(this);
        if (file.getBaseFile().exists())
            return file.readFully();
        if (!allowed)
            throw new IOException("初回校正が必要です");
        try (LocalAdb local = new LocalAdb(getFilesDir(), this::report)) {
            synchronized (this) {
                if (stopping) throw new InterruptedException();
                adb = local;
            }
            connect(local);
            synchronized (this) {
                if (stopping) throw new InterruptedException();
                calibrating = true;
            }
            report("校正値を取得中（約7秒）");
            byte[] result = Calibration.decode(local.bytes(script(helper, true)));
            FileOutputStream out = file.startWrite();
            try {
                out.write(result);
                file.finishWrite(out);
            } catch (IOException e) {
                file.failWrite(out);
                throw e;
            }
            return result;
        } finally {
            synchronized (this) {
                calibrating = false;
                adb = null;
            }
        }
    }

    private synchronized void connectionChanged(boolean active) {
        connected = active;
        generation++;
        if (!active) closeAdb();
        notifyAll();
    }

    private HeadOrigin headOrigin() {
        String info = "HeadOrigin model=" + Build.MODEL + " device=" + Build.DEVICE
            + " fw=" + Build.VERSION.INCREMENTAL;
        try {
            HeadOrigin origin = HeadOrigin.read(new File(HeadOrigin.PATH));
            Log.i(TAG, info + " source=config_head.txt head_m=" + origin);
            return origin;
        } catch (IOException | SecurityException e) {
            HeadOrigin origin = HeadOrigin.fallback(Build.MODEL, Build.DEVICE);
            String source = origin == HeadOrigin.ZERO ? "zero" : "fallback";
            Log.w(TAG, info + " source=" + source + " head_m=" + origin + " reason=" + e);
            return origin;
        }
    }

    private void capture(String pc, boolean allowed) {
        try {
            if ((!hasModel() && (Build.DEVICE.trim().isEmpty() || Build.UNKNOWN.equals(Build.DEVICE)))
                || Build.VERSION.INCREMENTAL.trim().isEmpty() || Build.UNKNOWN.equals(Build.VERSION.INCREMENTAL))
                throw new IllegalStateException("機種またはビルドを取得できません");
            byte[] helper = asset("capture");
            HeadOrigin origin = headOrigin();
            byte[] calibration = Calibration.withHeadOrigin(loadProfile(helper, allowed), origin);
            if (stopping) return;
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            String id = LocalAdb.hex(sha.digest(calibration)).substring(0, 16);
            try (HeadsetLink link = new HeadsetLink(pc, id, calibration, this::connectionChanged)) {
                link.start();
                while (!stopping) {
                    int session;
                    synchronized (this) {
                        if (!connected) report("PC 接続待ち（カメラ停止中）");
                        while (!connected && !stopping) wait();
                        if (stopping) return;
                        session = generation;
                    }
                    streamSession(link, helper, session);
                }
            }
        } catch (Exception e) {
            if (!stopping) {
                report("停止  " + e.getMessage());
                Log.e(TAG, "Capture failed", e);
            }
        } finally {
            if (stopping)
                report("停止中");
            new Handler(Looper.getMainLooper()).post(this::stopSelf);
        }
    }

    private void streamSession(HeadsetLink link, byte[] helper, int session) throws Exception {
        int delay = 1;
        while (true) {
            FrameStream frames = new FrameStream(link, session);
            try (LocalAdb local = new LocalAdb(getFilesDir(), this::report)) {
                synchronized (this) {
                    if (stopping || generation != session) return;
                    adb = local;
                }
                connect(local);
                report("4眼の短露光フレームを待機中");
                local.stream(script(helper, false), frames);
                // A helper exit can signal an incompatible camera ABI. Only retry ADB I/O.
                synchronized (this) {
                    if (stopping || generation != session) return;
                    throw new IllegalStateException("カメラ処理が終了しました");
                }
            } catch (IOException failure) {
                synchronized (this) {
                    if (stopping || generation != session) return;
                    if (frames.streaming) delay = 1;
                    report(failure.getMessage() + "  " + delay + "秒後に再接続");
                    wait(delay * 1000L);
                    delay = Math.min(delay * 2, 30);
                }
            } finally {
                synchronized (this) { adb = null; }
            }
        }
    }

    private final class FrameStream extends OutputStream {
        final HeadsetLink link;
        final byte[] line = new byte[2048];
        final int[] counts = new int[4];
        int length, spots;
        long last = System.nanoTime();
        final int session;
        boolean streaming;
        FrameStream(HeadsetLink link, int session) {
            this.link = link;
            this.session = session;
        }

        @Override
        public void write(int b) throws IOException {
            if (length == line.length)
                throw new IllegalStateException("フレーム長異常");
            line[length++] = (byte) b;
            if (b != '\n')
                return;
            String text = new String(line, 0, length - 1, StandardCharsets.US_ASCII);
            if (text.startsWith("E "))
                throw new IllegalStateException("CameraReader error " + text.substring(2));
            if (text.startsWith("F ")) {
                String[] fields = text.split(" ", 7);
                int cam = Integer.parseInt(fields[1]);
                counts[cam]++;
                spots += Integer.parseInt(fields[5]);
                synchronized (CaptureService.this) {
                    if (stopping || generation != session) throw new IOException("切断");
                    link.offer(line, length);
                }
                long now = System.nanoTime();
                if (now - last >= 2000000000L) {
                    streaming = true;
                    StringBuilder s = new StringBuilder("PC 接続中");
                    s.append("\n短露光 fps   ");
                    for (int i = 0; i < 4; i++) {
                        s.append(Math.round(counts[i] * 1e9 / (now - last))).append("   ");
                        counts[i] = 0;
                    }
                    report(s + "  光点候補 " + spots);
                    last = now;
                    spots = 0;
                }
            }
            length = 0;
        }
    }

    private void closeAdb() {
        LocalAdb local = adb;
        if (local != null)
            try {
                local.close();
            } catch (IOException e) {
                Log.w(TAG, "ADB close", e);
            }
    }

    private synchronized void shutdown() {
        stopping = true;
        if (calibrating)
            report("診断ファイルを片付けて停止します");
        else
            closeAdb();
        notifyAll();
        if (worker == null)
            stopSelf();
    }

    @Override
    public void onDestroy() {
        shutdown();
        running = false;
        super.onDestroy();
    }
}
