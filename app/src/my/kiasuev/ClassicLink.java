package my.kiasuev;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** The older kind of Bluetooth (serial port profile). Android asks for the PIN itself if the adapter is not paired yet. */
final class ClassicLink extends Link {
    private static final UUID SERIAL = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");

    private final boolean secure;
    private final Object lock = new Object();
    private final StringBuilder in = new StringBuilder();
    private volatile BluetoothSocket socket;
    private volatile boolean closed;

    ClassicLink(boolean secure) { this.secure = secure; }

    @Override
    void connect(BluetoothDevice device) throws IOException {
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        if (bt != null) bt.cancelDiscovery(); // searching makes connecting fail
        final BluetoothSocket s = secure ? device.createRfcommSocketToServiceRecord(SERIAL)
                : device.createInsecureRfcommSocketToServiceRecord(SERIAL);
        socket = s;
        if (closed) { close(); throw new IOException("cancelled"); }
        s.connect();
        how = "Bluetooth classic";
        final InputStream from = s.getInputStream();
        Thread t = new Thread(() -> {
            byte[] b = new byte[1024];
            try {
                while (true) {
                    int n = from.read(b);
                    if (n < 0) break;
                    synchronized (lock) {
                        for (int i = 0; i < n; i++) if (b[i] != 0) in.append((char) (b[i] & 0xFF));
                        lock.notifyAll();
                    }
                }
            } catch (IOException ignored) {
                // The link went down; send() reports it.
            }
            closed = true;
            synchronized (lock) { lock.notifyAll(); }
        }, "obd-reader");
        t.setDaemon(true);
        t.start();
    }

    @Override
    String send(String command, int timeoutMs) throws IOException {
        BluetoothSocket s = socket;
        if (closed || s == null) throw new IOException("not connected");
        synchronized (lock) { in.setLength(0); }
        s.getOutputStream().write((command + "\r").getBytes(StandardCharsets.US_ASCII));
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (true) {
                int prompt = in.indexOf(">");
                if (prompt >= 0) return in.substring(0, prompt).replace('\r', '\n').trim();
                if (closed) throw new IOException("link dropped");
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) throw new IOException("no reply to " + command);
                try {
                    lock.wait(Math.min(left, 500));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("stopped");
                }
            }
        }
    }

    @Override
    void close() {
        closed = true;
        BluetoothSocket s = socket;
        socket = null;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
        synchronized (lock) { lock.notifyAll(); }
    }
}
