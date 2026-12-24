package io.github.orzkwsk.questlhsync.pico;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

// Host test. Compile with Calibration.java, HeadOrigin.java and Android's
// org.json implementation (e.g. com.vaadin.external.google:android-json:0.0.20131108.vaadin1).
public final class HeadOriginTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void close(double a, double b) {
        check(Math.abs(a - b) < 1e-12);
    }

    private static void checkShift(byte[] original, HeadOrigin head, double dx, double dy, double dz)
            throws Exception {
        byte[] shifted = Calibration.withHeadOrigin(original, head);
        check(Arrays.equals(shifted, Calibration.withHeadOrigin(original, head)));
        JSONArray cameras = new JSONObject(new String(shifted, StandardCharsets.UTF_8))
            .getJSONArray("PicoCameraCalibration");
        check(cameras.length() == 4);
        for (int i = 0; i < 4; i++) {
            JSONArray t = cameras.getJSONObject(i).getJSONArray("DeviceFromCamera");
            close(t.getDouble(3), i + dx);
            close(t.getDouble(7), dy);
            close(t.getDouble(11), dz);
            close(t.getDouble(0), 1);
            close(t.getDouble(15), 1);
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("config_head", ".txt");
        try {
            JSONArray cameras = new JSONArray();
            for (int i = 0; i < 4; i++)
                cameras.put(new JSONObject().put("DeviceFromCamera",
                    new JSONArray("[1,0,0," + i + ",0,1,0,0,0,0,1,0,0,0,0,1]")));
            byte[] original = new JSONObject().put("PicoCameraCalibration", cameras)
                .toString().getBytes(StandardCharsets.UTF_8);
            Files.write(file, Arrays.asList("-0.05057 -0.01874 0.05194", "0.0 0.075 -0.0805"));
            check(Calibration.withHeadOrigin(original, HeadOrigin.read(file.toFile())) == original);
            check(HeadOrigin.fallback("A9210", "unknown") == HeadOrigin.ULTRA);
            check(HeadOrigin.fallback("A92U0", "unknown") == HeadOrigin.ULTRA);
            check(HeadOrigin.fallback("unknown", "sparrow") == HeadOrigin.ULTRA);
            checkShift(original, HeadOrigin.fallback("unknown", "PICOA8110"), 0, 0, 0.00885);
            checkShift(original, HeadOrigin.fallback("A7H10", "unknown"), -0.03235, 0.10469, -0.00176);
            checkShift(original, HeadOrigin.fallback("A7Q10", "unknown"), -0.03235, 0.10469, -0.00176);
            Files.write(file, Arrays.asList(" -0.04057\t-0.03874   0.08194 ", "0 0 0"));
            checkShift(original, HeadOrigin.read(file.toFile()), 0.02, 0.01, -0.03);
            for (String bad : new String[]{"", "0 0 0", "0.01 0.02", "0 0 0.1 1", "NaN 0 0",
                                          "0 0 Infinity", "0 0 x", "10 20 30"}) {
                Files.write(file, Arrays.asList(bad, "0.1 0.1 0.1"));
                try {
                    HeadOrigin.read(file.toFile());
                    throw new AssertionError(bad);
                } catch (IOException expected) { }
            }
            check(HeadOrigin.sameModel("A92U0", "A9210"));
            check(HeadOrigin.sameModel("unlisted", "unlisted"));
            check(!HeadOrigin.sameModel("unlisted", "other"));
            check(!HeadOrigin.sameModel("A7H10", "A7Q10"));
            HeadOrigin unknown = HeadOrigin.fallback("unlisted", "unknown");
            check(unknown == HeadOrigin.ZERO);
            checkShift(original, unknown, -0.01874, 0.05057, 0.05194);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
