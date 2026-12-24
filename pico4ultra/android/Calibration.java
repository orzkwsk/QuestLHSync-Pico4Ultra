package io.github.orzkwsk.questlhsync.pico;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// A9210 offline header with the four image masks omitted by capture.cpp.
final class Calibration {
    private static void require(boolean ok) throws IOException {
        if (!ok)
            throw new IOException("未対応または不正なカメラ校正データ");
    }

    private static double[] numbers(ByteBuffer data, int count) throws IOException {
        double[] result = new double[count];
        for (int i = 0; i < count; i++) {
            result[i] = data.getDouble();
            require(Double.isFinite(result[i]));
        }
        return result;
    }

    private static String values(double... v) {
        StringBuilder s = new StringBuilder();
        for (double d : v) {
            if (s.length() != 0) s.append(',');
            // Match the existing profile's decimal spelling for small lens terms.
            if (Math.abs(d) >= 0.0001 && Math.abs(d) < 0.001)
                s.append(BigDecimal.valueOf(d).toPlainString());
            else
                s.append(d);
        }
        return s.toString();
    }

    // Both the cached JSON and build.py's bundled profile use the original
    // A9210 origin. Apply the difference once per start, never to the cache.
    static byte[] withHeadOrigin(byte[] profile, HeadOrigin head) throws JSONException {
        HeadOrigin base = HeadOrigin.ULTRA;
        // Rhi^T * (base - head). Only translation changes, not wire offsets.
        double dx = base.y - head.y, dy = head.x - base.x, dz = base.z - head.z;
        if (dx == 0 && dy == 0 && dz == 0)
            return profile; // Keep the exact profile bytes and calibration-derived ID.
        JSONObject root = new JSONObject(new String(profile, StandardCharsets.UTF_8));
        JSONArray cameras = root.getJSONArray("PicoCameraCalibration");
        if (cameras.length() != 4) throw new JSONException("Expected four tracking cameras");
        for (int i = 0; i < cameras.length(); i++) {
            JSONArray t = cameras.getJSONObject(i).getJSONArray("DeviceFromCamera");
            if (t.length() != 16) throw new JSONException("Expected a 4x4 camera transform");
            t.put(3, t.getDouble(3) + dx);
            t.put(7, t.getDouble(7) + dy);
            t.put(11, t.getDouble(11) + dz);
        }
        return root.toString().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] decode(byte[] raw) throws IOException {
        if (raw.length < 64) {
            String error = new String(raw, StandardCharsets.US_ASCII).trim();
            switch (error) {
            case "E 20": throw new IOException("/sdcard/maps が存在するため診断記録を開始できません");
            case "E 23": throw new IOException("診断記録の停止失敗。端末を再起動してください");
            case "E 25": throw new IOException("診断ファイルの後片付けに失敗。/sdcard/maps を確認してください");
            default: throw new IOException("校正取得失敗 " + error);
            }
        }
        require(raw.length == 1229678 - 4 * 640 * 480);
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        byte[] version = "CommitID_4b828d51-dirty_OFFLINE_SLAM_0.0.0".getBytes(StandardCharsets.US_ASCII);
        require(b.getLong() == version.length);
        byte[] actual = new byte[version.length];
        b.get(actual);
        require(Arrays.equals(actual, version) && b.getLong() == 0);
        b.position(b.position() + 48);
        require(b.getLong() == 4);
        double[][] params = new double[4][];
        for (int i = 0; i < 4; i++) {
            for (int expected : new int[]{i, 5, 640, 480, 480, 640, 0})
                require(b.getInt() == expected);
            require(b.get() == 1 && b.getInt() == 12 && b.getInt() == 1);
            params[i] = numbers(b, 12);
            require(params[i][0] > 0 && params[i][1] > 0);
        }
        require(b.getLong() == 4);
        StringBuilder json = new StringBuilder(
            "{\"kind\":\"pico\",\"Device\":{\"DeviceType\":\"A9210\"},\"PicoCameraCalibration\":[");
        HeadOrigin base = HeadOrigin.ULTRA;
        for (int i = 0; i < 4; i++) {
            double[] p = params[i], t = numbers(b, 7);
            double w = t[0], x = t[1], y = t[2], z = t[3];
            require(Math.abs(Math.sqrt(w*w+x*x+y*y+z*z)-1) <= 1e-6);
            require(t[4]*t[4]+t[5]*t[5]+t[6]*t[6] < 0.09);
            // Keep the A9210 wire format compatible with existing device profiles.
            double ir = 1-0.0058;
            if (i != 0) json.append(',');
            json.append("{\"Id\":").append(i).append(",\"ImageSize\":[640,480],\"DeviceFromCamera\":[")
                .append(values(1-2*(y*y+z*z), 2*(x*y-z*w), 2*(x*z+y*w), t[4]-0.02-base.y,
                               2*(x*y+z*w), 1-2*(x*x+z*z), 2*(y*z-x*w), t[5]+0.05+base.x,
                               2*(x*z-y*w), 2*(y*z+x*w), 1-2*(x*x+y*y), t[6]+0.04-base.z))
                .append(",0,0,0,1],\"Projection\":{\"Model\":\"PinholeXY\",\"Coefficients\":[")
                .append(values(p[0]*ir,p[1]*ir,p[2],p[3]+1))
                .append("]},\"Distortion\":{\"Coefficients\":[")
                .append(values(p[4],p[5],p[6],p[7],p[8],p[9],p[11],p[10])).append("]}}");
        }
        return json.append("]}").toString().getBytes(StandardCharsets.US_ASCII);
    }
}
