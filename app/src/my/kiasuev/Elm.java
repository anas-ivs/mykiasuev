package my.kiasuev;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

/** ELM327/STN command layer: adapter setup, addressing, and multi-frame reply assembly. */
final class Elm {

    /** The car answered with an error, or did not answer; the Bluetooth link itself is fine. */
    static final class CarException extends Exception {
        CarException(String m) { super(m); }
    }

    private final Link link;
    private String header = "";
    private String flowControl = "";
    private boolean patient;
    /** Commands this adapter does not know. Copies of the ELM327 lack some; the car can still be read without them. */
    private final java.util.Set<String> lacks = new java.util.TreeSet<>();
    String adapterInfo = "";
    String adapterVolts = "";

    Elm(Link link) {
        this.link = link;
    }

    private String at(String c, int timeoutMs) throws IOException {
        ObdService.log("TX", c);
        String r = link.send(c, timeoutMs);
        ObdService.log("RX", r.replace('\n', ' '));
        return r;
    }

    private void expectOk(String c) throws IOException {
        String r = at(c, 2500);
        if (!r.toUpperCase(Locale.ROOT).contains("OK")) throw new IOException(c + " rejected: " + r);
    }

    /** For commands that only make things better. */
    private boolean wish(String c) throws IOException {
        String name = c.substring(0, Math.min(c.length(), c.startsWith("ATFC") ? 6 : 4));
        if (lacks.contains(name)) return false;
        if (at(c, 2500).toUpperCase(Locale.ROOT).contains("OK")) return true;
        lacks.add(name);
        Adapters.missing = String.join(" ", lacks);
        return false;
    }

    void init() throws IOException {
        Adapters.missing = "";
        header = "";
        flowControl = "";
        patient = false;
        try {
            at("ATZ", 6000);
        } catch (IOException e) {
            at("ATZ", 6000); // the first command after connecting is sometimes lost
        }
        expectOk("ATE0");   // no echo
        expectOk("ATL0");   // no line feeds
        wish("ATS0");   // no spaces
        expectOk("ATH1");   // show reply addresses
        expectOk("ATSP6");  // CAN 500 kbit, 11-bit addresses
        wish("ATAT1");  // adaptive timing
        adapterInfo = at("ATI", 2500);
        readVoltage();
    }

    void readVoltage() throws IOException {
        adapterVolts = link.send("ATRV", 2500).trim();
    }

    private void address(String h) throws IOException {
        if (h.equals(header)) return;
        int reply = Integer.parseInt(h, 16) + 8;
        expectOk("ATSH" + h);
        wish("ATCRA" + String.format(Locale.ROOT, "%03X", reply));
        boolean flow = wish("ATFCSH" + h);
        // The cabin controller sends its frames back to back and the adapter drops some of them,
        // so ask it to leave 10 ms between frames. The others are fine at full speed.
        String fc = h.equals("7B3") ? "30000A" : "300000";
        if (flow && !fc.equals(flowControl) && wish("ATFCSD" + fc)) {
            if (flowControl.isEmpty()) wish("ATFCSM1");
            flowControl = fc;
        }
        // The gear controller pauses after its first frame for longer than the adapter learns to wait from the
        // others, which cut off about a third of its replies. Use a fixed 200 ms for it.
        boolean slow = h.equals("7E2");
        if (slow != patient) {
            if (slow) wish("ATST32");
            wish(slow ? "ATAT0" : "ATAT1");
            patient = slow;
        }
        header = h;
    }

    /** Sends one request and returns the assembled reply payload, starting with the positive-response byte. */
    byte[] query(String h, String request) throws IOException, CarException {
        address(h);
        ObdService.log("TX", request);
        String raw = link.send(request, 4000).toUpperCase(Locale.ROOT);
        String replyId = String.format(Locale.ROOT, "%03X", Integer.parseInt(h, 16) + 8);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int total = -1;
        int next = 1;
        String negative = null;
        for (String line : raw.split("\n")) {
            line = line.replace(" ", "").trim();
            if (line.isEmpty()) continue;
            ObdService.log("RX", line);
            if (!line.matches("[0-9A-F]+") || line.length() < 5 || (line.length() - 3) % 2 != 0) {
                if (line.contains("NODATA")) throw new CarException("no data");
                if (line.contains("ERROR") || line.contains("UNABLE") || line.contains("STOPPED")
                        || line.contains("BUFFER") || line.contains("?"))
                    throw new CarException(line);
                continue;
            }
            if (!line.startsWith(replyId)) continue;
            byte[] b = hex(line.substring(3));
            int type = (b[0] & 0xF0) >> 4;
            if (type == 0) {                       // single frame
                int len = b[0] & 0x0F;
                if (len >= 3 && b.length > 3 && (b[1] & 0xFF) == 0x7F) {
                    negative = String.format(Locale.ROOT, "refused, code %02X", b[3] & 0xFF);
                    continue;                      // code 78 means "wait", the real reply follows
                }
                out.reset();
                total = len;
                out.write(b, 1, Math.min(len, b.length - 1));
            } else if (type == 1 && b.length >= 2) { // first frame
                out.reset();
                total = ((b[0] & 0x0F) << 8) | (b[1] & 0xFF);
                out.write(b, 2, b.length - 2);
                next = 1;
            } else if (type == 2 && total > 0) {     // consecutive frame
                if ((b[0] & 0x0F) != next) throw new CarException("lost frame " + next);
                next = (next + 1) & 0x0F;
                out.write(b, 1, b.length - 1);
            }
        }
        if (total < 0) throw new CarException(negative != null ? negative : "unreadable reply");
        byte[] all = out.toByteArray();
        // The cabin controller's last frame goes missing at times. Everything before it is still good, and
        // values that need the missing bytes simply are not updated.
        if (total - all.length > 7) throw new CarException("short reply " + all.length + "/" + total);
        byte[] payload = java.util.Arrays.copyOf(all, Math.min(total, all.length));
        int expected = (Integer.parseInt(request.substring(0, 2), 16) + 0x40) & 0xFF;
        if ((payload[0] & 0xFF) != expected) throw new CarException("unexpected reply type");
        return payload;
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
