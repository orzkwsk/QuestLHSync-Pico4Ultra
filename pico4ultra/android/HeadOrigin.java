package io.github.orzkwsk.questlhsync.pico;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

// config_head.txt is in head axes (right, up, back), in metres.
// DeviceFromCamera is encoded in IMU axes (up, left, back) on A9210.
final class HeadOrigin {
    static final String PATH = "/system/etc/pvr/config/config_head.txt";
    static final HeadOrigin ULTRA = new HeadOrigin(-0.05057, -0.01874, 0.05194);
    private static final HeadOrigin PICO_4 = new HeadOrigin(-0.05057, -0.01874, 0.04309);
    private static final HeadOrigin NEO_3 = new HeadOrigin(0.05412, 0.01361, 0.05370);
    private static final HeadOrigin G3 = new HeadOrigin(0.05412, 0.01361, 0.05370);
    static final HeadOrigin ZERO = new HeadOrigin(0, 0, 0);

    final double x, y, z;

    private HeadOrigin(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    // Only use these if the file could not be read or validated. These IDs
    // do not grant access to the A9210 camera ABI or select its axis mapping.
    private static HeadOrigin known(String id) {
        switch (id) {
        case "A9210": case "A92U0": case "PICOA9210": case "sparrow": return ULTRA;
        case "A8110": case "PICOA8110": return PICO_4;
        case "A7H10": case "PICOA7H10": return NEO_3;
        case "A7Q10": case "PICOA7Q10": return G3;
        default: return null;
        }
    }

    // The same Ultra reports A92U0 to apps and A9210 to the local shell.
    static boolean sameModel(String model, String shellModel) {
        return model.equals(shellModel) || ("A92U0".equals(model) && "A9210".equals(shellModel));
    }

    static HeadOrigin fallback(String model, String device) {
        HeadOrigin result = known(model);
        if (result == null) result = known(device);
        return result != null ? result : ZERO;
    }

    static HeadOrigin read(File file) throws IOException {
        try (BufferedReader in = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            String line = in.readLine(); // The second line is a separate parameter.
            String[] v = line == null ? new String[0] : line.trim().split("\\s+");
            if (v.length == 3) {
                double x = Double.parseDouble(v[0]);
                double y = Double.parseDouble(v[1]);
                double z = Double.parseDouble(v[2]);
                double length2 = x*x + y*y + z*z;
                if (length2 > 0 && length2 < 0.09)
                    return new HeadOrigin(x, y, z);
            }
        } catch (NumberFormatException e) {
            throw new IOException("config_head.txt の数値が不正です", e);
        }
        throw new IOException("config_head.txt の形式または原点が不正です");
    }

    @Override public String toString() {
        return "(" + x + "," + y + "," + z + ")";
    }
}
