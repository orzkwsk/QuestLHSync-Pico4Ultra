package io.github.orzkwsk.questlhsync.pico;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;
import java.net.Inet4Address;

public final class MainActivity extends Activity {
    private final EditText[] octets = new EditText[4];
    private Button importWifi;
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

    private byte[] wifiAddress() {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        Network network = manager.getActiveNetwork();
        if (network == null) return null;
        NetworkCapabilities caps = manager.getNetworkCapabilities(network);
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null;
        LinkProperties links = manager.getLinkProperties(network);
        if (links == null) return null;
        for (LinkAddress link : links.getLinkAddresses()) {
            if (link.getAddress() instanceof Inet4Address && !link.getAddress().isLoopbackAddress())
                return link.getAddress().getAddress();
        }
        return null;
    }

    private void importWifiPrefix() {
        byte[] ip = wifiAddress();
        if (ip == null) {
            Toast.makeText(this, "Wi-Fi の IPv4 を取得できません。手動で入力してください。", Toast.LENGTH_LONG).show();
            return;
        }
        for (int i = 0; i < 3; i++)
            octets[i].setText(Integer.toString(ip[i] & 255));
        octets[3].requestFocus();
        octets[3].selectAll();
    }

    private String pcAddress() {
        String[] parts = new String[4];
        for (int i = 0; i < parts.length; i++) {
            String text = octets[i].getText().toString();
            int value = text.matches("[0-9]{1,3}") ? Integer.parseInt(text) : -1;
            if (value < 0 || value > 255) {
                octets[i].requestFocus();
                octets[i].setError("0～255 を入力してください");
                return null;
            }
            parts[i] = Integer.toString(value);
        }
        return String.join(".", parts);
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
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        importWifi = new Button(this);
        importWifi.setAllCaps(false);
        importWifi.setText("Wi-Fiから取得");
        importWifi.setContentDescription("Wi-Fiから先頭3オクテットを取得");
        importWifi.setOnClickListener(v -> importWifiPrefix());
        row.addView(importWifi);
        for (int i = 0; i < octets.length; i++) {
            if (i > 0) label(row, ".", 22);
            EditText field = new EditText(this);
            octets[i] = field;
            field.setInputType(InputType.TYPE_CLASS_NUMBER);
            field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(3)});
            field.setEms(4);
            field.setGravity(Gravity.CENTER);
            field.setSelectAllOnFocus(true);
            field.setImeOptions(i == 3 ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT);
            row.addView(field);
        }
        box.addView(row);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open("pc.txt")))) {
            String saved = getPreferences(0).getString("pc", reader.readLine());
            if (saved != null) {
                String[] parts = saved.split("\\.", -1);
                if (parts.length == 4) {
                    for (int i = 0; i < parts.length; i++) octets[i].setText(parts[i]);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        button = new Button(this);
        button.setMinWidth(360);
        button.setOnClickListener(v -> {
            Intent service = new Intent(this, CaptureService.class);
            if (CaptureService.running) {
                startService(service.setAction("stop"));
                return;
            }
            String address = pcAddress();
            if (address == null) return;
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
            for (EditText field : octets) field.setEnabled(!active);
            importWifi.setEnabled(!active);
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
