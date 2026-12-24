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

    private static final String ORIGINAL_BUILD = "1786140970";

    private static AtomicFile profile(Context context) {
        // Preserve the original profile and keep arbitrary build strings out of paths.
        String build = Build.VERSION.INCREMENTAL;
        String key = ORIGINAL_BUILD.equals(build) ? build
            : UUID.nameUUIDFromBytes(build.getBytes(StandardCharsets.UTF_8)).toString();
        return new AtomicFile(new File(context.getFilesDir(), "A9210-" + key + ".json"));
    }

    private static boolean hasPreset(Context context) {
        if (!ORIGINAL_BUILD.equals(Build.VERSION.INCREMENTAL)) return false;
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
        if (!"A9210".equals(local.text("getprop ro.product.model")))
            throw new IllegalStateException("対応機種は PICO 4 Ultra (A9210) のみです");
        if (!Build.VERSION.INCREMENTAL.equals(local.text("getprop ro.build.version.incremental")))
            throw new IllegalStateException("ADB のビルドが端末と一致しません");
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

    private HeadOrigin headOrigin() throws IOException {
        String info = "HeadOrigin model=" + Build.MODEL + " device=" + Build.DEVICE
            + " fw=" + Build.VERSION.INCREMENTAL;
        try {
            HeadOrigin origin = HeadOrigin.read(new File(HeadOrigin.PATH));
            Log.i(TAG, info + " source=config_head.txt head_m=" + origin);
            return origin;
        } catch (IOException | SecurityException e) {
            HeadOrigin origin = HeadOrigin.fallback(Build.MODEL, Build.DEVICE);
            Log.w(TAG, info + " source=fallback head_m=" + origin + " reason=" + e);
            return origin;
        }
    }

    private void capture(String pc, boolean allowed) {
        try {
            if (Build.VERSION.INCREMENTAL.trim().isEmpty() || Build.UNKNOWN.equals(Build.VERSION.INCREMENTAL))
                throw new IllegalStateException("ビルドを取得できません");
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
                synchronized (this) {
                    if (stopping || generation != session) return;
                    throw frames.cameraFailure("カメラ処理が終了しました");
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

        private IOException cameraFailure(String message) {
            // Avoid repeatedly starting a potentially incompatible camera ABI.
            if (!streaming && !ORIGINAL_BUILD.equals(Build.VERSION.INCREMENTAL))
                throw new IllegalStateException(message);
            return new IOException(message);
        }

        @Override
        public void write(int b) throws IOException {
            if (length == line.length)
                throw cameraFailure("フレーム長異常");
            line[length++] = (byte) b;
            if (b != '\n')
                return;
            String text = new String(line, 0, length - 1, StandardCharsets.US_ASCII);
            if (text.startsWith("E "))
                throw cameraFailure("CameraReader error " + text.substring(2));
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
