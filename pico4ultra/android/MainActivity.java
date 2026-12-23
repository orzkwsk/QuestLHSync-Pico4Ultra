package io.github.orzkwsk.questlhsync.pico;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.net.InetAddresses;
import android.view.Gravity;
import android.widget.*;
import java.io.*;

public final class MainActivity extends Activity {
    private EditText pc;
    private TextView status;
    private Button button;

    private TextView label(LinearLayout box, String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER);
        box.addView(view);
        return view;
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xff101a26);
        label(box, "PicoLHSync", 30).setTextColor(0xff69ddd1);
        label(box, "SteamVR PC の IPv4 アドレス", 16);
        pc = new EditText(this);
        pc.setInputType(InputType.TYPE_CLASS_PHONE);
        pc.setGravity(Gravity.CENTER);
        pc.setEms(14);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open("pc.txt")))) {
            pc.setText(getPreferences(0).getString("pc", reader.readLine()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        box.addView(pc);
        button = new Button(this);
        button.setMinWidth(360);
        button.setOnClickListener(v -> {
            Intent service = new Intent(this, CaptureService.class);
            if (CaptureService.running) {
                startService(service.setAction("stop"));
                return;
            }
            String address = pc.getText().toString().trim();
            if (!InetAddresses.isNumericAddress(address) || address.contains(":")) {
                pc.setError("IPv4 を入力してください");
                return;
            }
            getPreferences(0).edit().putString("pc", address).apply();
            service.putExtra("pc", address);
            if (CaptureService.needsCalibration(this)) {
                new AlertDialog.Builder(this)
                    .setTitle("この端末のカメラ校正値を取得")
                    .setMessage("初回のみPICOのSLAM診断を約4秒間実行します。カメラ画像を含む記録が一時的に"
                        + "/sdcard/maps に保存されます。校正値だけをアプリに保存し、今回の診断ファイルを削除します。"
                        + "既存の maps がある場合は開始しません。")
                    .setPositiveButton("取得して開始", (d, which) ->
                        startForegroundService(service.putExtra("calibrate", true)))
                    .setNegativeButton("キャンセル", null).show();
            } else {
                startForegroundService(service);
            }
        });
        box.addView(button);
        status = label(box, "", 18);
        status.setMinLines(2);
        label(box,
            "指定PCの接続中だけ内部ADBで4眼の光点を取得します。\n切断後は接続待ちに戻ります。「停止」で待機も終了します。",
            14);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(box);
        setContentView(scroll);
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            boolean active = CaptureService.running;
            status.setText(CaptureService.status);
            pc.setEnabled(!active);
            button.setText(active ? "停止" : "カメラ取得を開始");
            status.postDelayed(this, 500);
        }
    };
    @Override
    protected void onResume() {
        super.onResume();
        refresh.run();
    }
    @Override
    protected void onPause() {
        status.removeCallbacks(refresh);
        super.onPause();
    }
}
