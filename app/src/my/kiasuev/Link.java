package my.kiasuev;

import android.bluetooth.BluetoothDevice;

import java.io.IOException;

/** A serial-style connection to an adapter: write a command, read until the '>' prompt. */
abstract class Link {
    /** What was used, for the adapter report. */
    volatile String how = "";

    abstract void connect(BluetoothDevice device) throws IOException;

    abstract String send(String command, int timeoutMs) throws IOException;

    /** Safe from any thread; a waiting call then fails. */
    abstract void close();
}
