package my.kiasuev;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** A serial-style link to the adapter over Bluetooth LE: write a command, read until the '>' prompt. */
final class BleLink extends Link {
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int IDLE = 0, LINKED = 1, READY = 2, FAILED = -1;

    private final Context ctx;
    private final Object lock = new Object();
    private final StringBuilder in = new StringBuilder();
    private volatile BluetoothGatt gatt;
    private BluetoothGattCharacteristic tx, rx;
    private volatile int state = IDLE;
    private volatile String failReason = "";
    private boolean writeDone;
    private int descStatus = Integer.MIN_VALUE;
    private int mtu = 23;

    BleLink(Context ctx) {
        this.ctx = ctx;
    }

    boolean isReady() {
        return state == READY;
    }

    /** Connects, finds the serial characteristics and turns on notifications. Blocks up to ~25 s. */
    @Override
    void connect(BluetoothDevice device) throws IOException {
        state = IDLE;
        failReason = "";
        gatt = device.connectGatt(ctx, false, events, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) throw new IOException("connectGatt returned null");

        long deadline = System.currentTimeMillis() + 15_000;
        synchronized (lock) {
            while (state == IDLE && System.currentTimeMillis() < deadline) waitQuiet(500);
            while (state == LINKED && rx == null && System.currentTimeMillis() < deadline) waitQuiet(500);
        }
        if (state == FAILED) throw new IOException("connect failed: " + failReason);
        if (state != LINKED || rx == null || tx == null) throw new IOException("connect timeout");

        // Turning on notifications is also what triggers pairing on a new adapter, so retry.
        IOException last = null;
        for (int attempt = 1; attempt <= 4; attempt++) {
            try {
                enableNotifications();
                state = READY;
                return;
            } catch (IOException e) {
                last = e;
                ObdService.log("notify attempt " + attempt + ": " + e.getMessage());
                if (state == FAILED) break;
                sleepQuiet(2500);
            }
        }
        throw last != null ? last : new IOException("notify failed");
    }

    private void enableNotifications() throws IOException {
        if (!gatt.setCharacteristicNotification(rx, true)) throw new IOException("setNotification refused");
        BluetoothGattDescriptor d = rx.getDescriptor(CCCD);
        if (d == null) return; // some adapters notify without a descriptor
        boolean indicate = (rx.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
        d.setValue(indicate ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        synchronized (lock) {
            descStatus = Integer.MIN_VALUE;
            if (!gatt.writeDescriptor(d)) throw new IOException("writeDescriptor refused");
            long deadline = System.currentTimeMillis() + 8000;
            while (descStatus == Integer.MIN_VALUE && state != FAILED && System.currentTimeMillis() < deadline)
                waitQuiet(500);
            if (descStatus != BluetoothGatt.GATT_SUCCESS) throw new IOException("descriptor status " + descStatus);
        }
    }

    /** Sends one command and returns everything received before the '>' prompt. */
    @Override
    String send(String command, int timeoutMs) throws IOException {
        if (state != READY) throw new IOException("not connected");
        synchronized (lock) {
            in.setLength(0);
        }
        byte[] data = (command + "\r").getBytes(StandardCharsets.US_ASCII);
        int chunk = Math.max(20, mtu - 3);
        boolean noResponse = (tx.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0;
        tx.setWriteType(noResponse ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        for (int off = 0; off < data.length; off += chunk) {
            int n = Math.min(chunk, data.length - off);
            byte[] part = new byte[n];
            System.arraycopy(data, off, part, 0, n);
            synchronized (lock) {
                writeDone = false;
                tx.setValue(part);
                if (!gatt.writeCharacteristic(tx)) throw new IOException("write refused");
                long deadline = System.currentTimeMillis() + 3000;
                while (!writeDone && state == READY && System.currentTimeMillis() < deadline) waitQuiet(200);
                if (!writeDone) throw new IOException("write timeout");
            }
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (true) {
                int prompt = in.indexOf(">");
                if (prompt >= 0) return in.substring(0, prompt).replace('\r', '\n').trim();
                if (state != READY) throw new IOException("link dropped");
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) throw new IOException("no reply to " + command);
                waitQuiet(Math.min(left, 500));
            }
        }
    }

    @Override
    void close() {
        state = FAILED;
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try { g.disconnect(); } catch (RuntimeException ignored) { }
            try { g.close(); } catch (RuntimeException ignored) { }
        }
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    /** Something to subscribe to and something to write in one service, or null. */
    private static BluetoothGattCharacteristic[] serial(BluetoothGattService s) {
        BluetoothGattCharacteristic n = null, w = null;
        for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
            int pr = c.getProperties();
            if (n == null && (pr & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                    | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) n = c;
            if (w == null && (pr & (BluetoothGattCharacteristic.PROPERTY_WRITE
                    | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) w = c;
        }
        return n != null && w != null ? new BluetoothGattCharacteristic[]{n, w} : null;
    }

    // ---- callbacks (binder threads) ----

    private final BluetoothGattCallback events = new BluetoothGattCallback() {
    @Override
    public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            state = LINKED;
            if (!g.requestMtu(185)) g.discoverServices();
        } else {
            failReason = "status " + status + " state " + newState;
            if (state != FAILED) ObdService.log("link down: " + failReason);
            state = FAILED;
        }
        wake();
    }

    @Override
    public void onMtuChanged(BluetoothGatt g, int newMtu, int status) {
        if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu;
        g.discoverServices();
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt g, int status) {
        BluetoothGattCharacteristic notify = null, write = null;
        // Preferred: the adapter's documented serial service (FFF0: FFF1 notify, FFF2 write).
        for (BluetoothGattService s : g.getServices()) {
            if (!s.getUuid().toString().startsWith("0000fff0")) continue;
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                String u = c.getUuid().toString();
                if (u.startsWith("0000fff1")) notify = c;
                if (u.startsWith("0000fff2")) write = c;
            }
        }
        // Serial services that other makers use, then the first vendor service that fits.
        for (String known : new String[]{"000018f0", "0000ffe0", "e7810a71"})
            if (notify == null || write == null)
                for (BluetoothGattService s : g.getServices())
                    if (s.getUuid().toString().startsWith(known)) {
                        BluetoothGattCharacteristic[] c = serial(s);
                        if (c != null) { notify = c[0]; write = c[1]; }
                    }
        // Fallback: first vendor service that has something to subscribe to and something to write.
        if (notify == null || write == null) {
            for (BluetoothGattService s : g.getServices()) {
                String su = s.getUuid().toString();
                if (su.startsWith("00001800") || su.startsWith("00001801") || su.startsWith("0000180a")) continue;
                BluetoothGattCharacteristic[] c = serial(s);
                if (c != null) { notify = c[0]; write = c[1]; break; }
            }
        }
        StringBuilder sb = new StringBuilder("services:");
        for (BluetoothGattService s : g.getServices()) sb.append(' ').append(s.getUuid().toString(), 4, 8);
        ObdService.log(sb.toString());
        if (notify == null || write == null) {
            failReason = "no serial characteristics found";
            state = FAILED;
        } else {
            ObdService.log("using notify " + notify.getUuid().toString().substring(4, 8)
                    + ", write " + write.getUuid().toString().substring(4, 8) + ", mtu " + mtu);
            how = "Bluetooth LE, service " + notify.getService().getUuid().toString().substring(4, 8);
            tx = write;
            rx = notify;
        }
        wake();
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
        synchronized (lock) {
            descStatus = status;
            lock.notifyAll();
        }
    }

    @Override
    public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
        synchronized (lock) {
            writeDone = true;
            lock.notifyAll();
        }
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
        byte[] v = c.getValue();
        if (v == null) return;
        synchronized (lock) {
            in.append(new String(v, StandardCharsets.ISO_8859_1));
            lock.notifyAll();
        }
    }

    };

    private void wake() {
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    private void waitQuiet(long ms) {
        try {
            lock.wait(Math.max(1, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            state = FAILED;
            failReason = "interrupted";
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
