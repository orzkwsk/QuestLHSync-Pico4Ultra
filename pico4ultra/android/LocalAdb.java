package io.github.orzkwsk.questlhsync.pico;

import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.math.BigInteger;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.*;
import javax.crypto.Cipher;

final class LocalAdb implements Closeable {
    interface Logger {
        void log(String message);
    }
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f;
    private static final int OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private final Socket socket = new Socket();
    private final KeyPair keys;
    private final Logger logger;
    private DataInputStream input;
    private OutputStream output;
    private int nextId = 1, maxData = 4096;

    LocalAdb(File directory, Logger logger) throws Exception {
        this.logger = logger;
        File privateFile = new File(directory, "adb-private.pk8"),
             publicFile = new File(directory, "adb-public.x509");
        if (privateFile.isFile() && publicFile.isFile()) {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            keys = new KeyPair(factory.generatePublic(new X509EncodedKeySpec(readFile(publicFile))),
                factory.generatePrivate(new PKCS8EncodedKeySpec(readFile(privateFile))));
        } else {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keys = generator.generateKeyPair();
            writeFile(privateFile, keys.getPrivate().getEncoded());
            writeFile(publicFile, keys.getPublic().getEncoded());
        }
    }
    void connect() throws Exception {
        socket.connect(new InetSocketAddress("127.0.0.1", 5555), 5000);
        socket.setSoTimeout(120000);
        socket.setTcpNoDelay(true);
        input = new DataInputStream(socket.getInputStream());
        output = socket.getOutputStream();

        send(CNXN, 0x01000000, 262144, "host::PicoLHSync\0".getBytes(StandardCharsets.UTF_8));
        int challenges = 0;
        while (true) {
            Packet p = receive();
            if (p.command == CNXN) {
                maxData = Math.min(p.arg1, 262144);
                socket.setSoTimeout(20000);
                logger.log("内部ADB 接続済み");
                return;
            }
            if (p.command != AUTH || p.arg0 != 1 || p.data.length != 20)
                throw new IOException("Unexpected handshake packet");
            if (challenges++ == 0) {
                byte[] prefix = new byte[] {
                    0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0, 0x04, 0x14};
                byte[] digest = new byte[prefix.length + 20];
                System.arraycopy(prefix, 0, digest, 0, prefix.length);
                System.arraycopy(p.data, 0, digest, prefix.length, 20);
                Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                rsa.init(Cipher.ENCRYPT_MODE, keys.getPrivate());
                send(AUTH, 2, 0, rsa.doFinal(digest));
            } else if (challenges == 2) {
                byte[] binary = androidPublicKey((RSAPublicKey) keys.getPublic());
                String fingerprint = hex(MessageDigest.getInstance("MD5").digest(binary));
                String publicKey = Base64.encodeToString(binary, Base64.NO_WRAP) + " PicoLHSync@device\0";
                send(AUTH, 3, 0, publicKey.getBytes(StandardCharsets.UTF_8));
                logger.log("USBデバッグを許可してください  " + fingerprint);
            } else
                throw new IOException("Authentication rejected");
        }
    }
    void stream(String command, OutputStream result) throws IOException {
        int local = nextId++, remote = 0;
        byte[] destination = ("exec:" + command + "\0").getBytes(StandardCharsets.UTF_8);
        if (destination.length > maxData)
            throw new IOException("Command exceeds negotiated packet size");
        send(OPEN, local, 0, destination);

        while (true) {
            Packet p = receive();
            if (p.arg1 != local) {
                if (p.command == CLSE)
                    continue;
                throw new IOException("Unexpected stream id");
            }
            if (p.command == OKAY) {
                remote = p.arg0;
                continue;
            }
            if (p.command == WRTE) {
                if (remote == 0 || p.arg0 != remote)
                    throw new IOException("Invalid or oversized command output");
                result.write(p.data);
                send(OKAY, local, remote, new byte[0]);
                continue;
            }
            if (p.command == CLSE) {
                if (remote == 0)
                    throw new IOException("ADB refused exec service");
                send(CLSE, local, remote, new byte[0]);
                return;
            }
            throw new IOException("Unexpected stream packet");
        }
    }
    byte[] bytes(String command) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        stream(command, new FilterOutputStream(bytes) {
            @Override
            public void write(byte[] data, int off, int len) throws IOException {
                if (bytes.size() + len > 8192)
                    throw new IOException("Oversized command output");
                out.write(data, off, len);
            }
        });
        return bytes.toByteArray();
    }
    String text(String command) throws IOException {
        return new String(bytes(command), StandardCharsets.UTF_8).trim();
    }
    private void send(int command, int arg0, int arg1, byte[] bytes) throws IOException {
        int sum = 0;
        for (byte b : bytes) sum += b & 255;
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(bytes.length)
            .putInt(sum)
            .putInt(command ^ -1);
        output.write(header.array());
        output.write(bytes);
        output.flush();
    }
    private Packet receive() throws IOException {
        byte[] header = new byte[24];
        input.readFully(header);
        ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        Packet p = new Packet();
        p.command = b.getInt();
        p.arg0 = b.getInt();
        p.arg1 = b.getInt();
        int size = b.getInt(), checksum = b.getInt(), magic = b.getInt();
        if (size < 0 || size > 1048576 || magic != (p.command ^ -1))
            throw new IOException("Invalid ADB header");
        p.data = new byte[size];
        input.readFully(p.data);
        int sum = 0;
        for (byte value : p.data) sum += value & 255;
        if (sum != checksum)
            throw new IOException("Invalid ADB checksum");
        return p;
    }
    private static byte[] androidPublicKey(RSAPublicKey key) {
        BigInteger n = key.getModulus(), word = BigInteger.ONE.shiftLeft(32);
        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(word.subtract(n.modInverse(word)).intValue());
        putLittle(b, n, 256);
        putLittle(b, BigInteger.ONE.shiftLeft(4096).mod(n), 256);
        b.putInt(key.getPublicExponent().intValue());
        return b.array();
    }
    private static void putLittle(ByteBuffer output, BigInteger number, int count) {
        byte[] bytes = number.toByteArray();
        for (int i = 0; i < count; i++) output.put(i < bytes.length ? bytes[bytes.length - 1 - i] : 0);
    }
    private static byte[] readFile(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return bytes.toByteArray();
        }
    }
    static void writeFile(File file, byte[] data) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(data);
        }
    }
    static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
    @Override
    public void close() throws IOException {
        socket.close();
    }
    private static class Packet {
        int command, arg0, arg1;
        byte[] data;
    }
}
