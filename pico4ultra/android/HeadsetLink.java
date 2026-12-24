package io.github.orzkwsk.questlhsync.pico;

import android.os.Build;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;

// QuestLHSync v1. Only the configured PC can discover or receive sightings.
final class HeadsetLink implements Closeable {
    private final InetAddress pc;
    private final String id;
    private final byte[] calibration;
    private final ServerSocket server;
    private final DatagramSocket discovery;
    private volatile Socket peer;
    interface Listener {
        void connectionChanged(boolean connected);
    }
    private final Listener listener;
    private volatile ArrayBlockingQueue<byte[]> frames;

    HeadsetLink(String address, String id, byte[] calibration, Listener listener) throws IOException {
        this.listener = listener;
        pc = InetAddress.getByName(address);
        this.id = id;
        this.calibration = calibration;
        server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(47280), 1);
            discovery = new DatagramSocket(47281);
        } catch (IOException ex) {
            server.close();
            throw ex;
        }
    }

    void start() {
        new Thread(this::discover, "Discovery").start();
        new Thread(this::accept, "QuestLHSync").start();
    }

    boolean connected() {
        return frames != null;
    }

    void offer(byte[] data, int length) {
        ArrayBlockingQueue<byte[]> q = frames;
        if (q != null && !q.offer(Arrays.copyOf(data, length))) {
            // Reconnect instead of feeding an increasingly stale pose history.
            Socket client = peer;
            if (client != null && frames == q)
                disconnect(client);
        }
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private void discover() {
        String hello = "QLHS 1 " + id + " 47280 PICO_4_Ultra ";
        while (!discovery.isClosed()) {
            try {
                DatagramPacket p = new DatagramPacket(new byte[32], 32);
                discovery.receive(p);
                if (pc.equals(p.getAddress()) && p.getLength() == 5
                    && "QLHS?".equals(new String(p.getData(), 0, 5, StandardCharsets.US_ASCII))) {
                    byte[] reply = ascii(hello + (connected() ? "busy" : "idle"));
                    discovery.send(new DatagramPacket(reply, reply.length, p.getSocketAddress()));
                }
            } catch (IOException ex) {
                if (!discovery.isClosed())
                    Log.w("PicoLHSync", "Discovery", ex);
            }
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try (Socket client = server.accept()) {
                if (!pc.equals(client.getInetAddress()))
                    continue;
                peer = client;
                if (server.isClosed())
                    break;
                session(client);
            } catch (IOException ex) {
                if (!server.isClosed())
                    Log.i("PicoLHSync", "PC disconnected: " + ex.getMessage());
            } finally {
                frames = null;
                peer = null;
            }
        }
    }

    private void session(Socket client) throws IOException {
        client.setSoTimeout(5000);
        client.setTcpNoDelay(true);
        OutputStream out = client.getOutputStream();
        out.write(
            ascii("H QuestLHSync 1 serial=" + id + " model=PICO_4_Ultra fw="
                + Build.VERSION.INCREMENTAL.replaceAll("[^a-zA-Z0-9._-]", "_") + " module=PicoLHSync\n"
                + "C " + calibration.length + " pico/A9210\n"));
        out.write(calibration);
        ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(24);
        Thread writer = new Thread(() -> {
            try {
                while (!client.isClosed()) {
                    byte[] data = queue.take();
                    synchronized (out) {
                        out.write(data);
                    }
                }
            } catch (IOException ex) {
                disconnect(client);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }, "Sightings");
        writer.start();
        try {
            BufferedInputStream in = new BufferedInputStream(client.getInputStream());
            byte[] line = new byte[80];
            int n = 0;
            for (int b; (b = in.read()) != -1;) {
                if (b != '\n') {
                    if (n == line.length)
                        throw new IOException("Long ping");
                    line[n++] = (byte) b;
                    continue;
                }
                long now = System.nanoTime();
                String request = new String(line, 0, n, StandardCharsets.US_ASCII);
                n = 0;
                if (!request.matches("P [0-9]{1,10} [0-9]{1,19}"))
                    throw new IOException("Invalid ping");
                synchronized (out) {
                    out.write(ascii("Q" + request.substring(1) + " " + now + "\n"));
                }
                if (frames == null) {
                    frames = queue;
                    listener.connectionChanged(true);
                }
            }
        } finally {
            if (frames != null) {
                frames = null;
                listener.connectionChanged(false);
            }
            writer.interrupt();
        }
    }

    private static void disconnect(Socket s) {
        try {
            s.close();
        } catch (IOException ex) {
            Log.w("PicoLHSync", "Closing PC link", ex);
        }
    }

    @Override
    public void close() throws IOException {
        discovery.close();
        server.close();
        Socket s = peer;
        if (s != null)
            disconnect(s);
    }
}
