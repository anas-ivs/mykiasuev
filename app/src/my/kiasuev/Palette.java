package my.kiasuev;

/** Night and day colours. */
final class Palette {
    int bg, card, subtle, rail, border, borderStrong, track, trackUnavail, text, text2, text3,
            drive, driveWash, regen, regenWash, charge, chargeWash, limit, warning, warningWash, critical, criticalWash,
            stale, staleLine, noData, activePill, wheelFill, wheelStroke, carFill, carStroke, toggleOff, thumb,
            logTx, logRx, logWarn;

    static final Palette DARK = of(0x0B0E0F, 0x161B1C, 0x232A2C, 0x0B0E0F, 0x2A3234, 0x4A5659, 0x3A4447, 0x232A2C,
            0xF5F8F6, 0xB3BEBB, 0x8E9A97, 0x5B9BFF, 0x14233B, 0x35D391, 0x10291F, 0x35D391, 0x10291F, 0xF5F8F6,
            0xFFB13D, 0x2B200D, 0xF85149, 0x2D1418, 0x7C8885, 0xC79A55, 0x5A6664, 0x1B2B45, 0x2A3234, 0x7C8885,
            0x1B2122, 0x4A5659, 0x3A4447, 0xF5F8F6, 0x7FB1FF, 0x35D391, 0xFFB13D);
    static final Palette LIGHT = of(0xFFFFFF, 0xEEF1EE, 0xDDE3DF, 0xFFFFFF, 0xCDD5D1, 0x9BA7A3, 0xB9C2BE, 0xDDE3DF,
            0x0E1314, 0x465052, 0x5F6B69, 0x1557D6, 0xDCE7FB, 0x087A4C, 0xD9F0E5, 0x087A4C, 0xD9F0E5, 0x0E1314,
            0xA85400, 0xFEF3C7, 0xC81E2B, 0xFEE2E2, 0x75817E, 0x9A6A1C, 0x8D9996, 0xCFDEFA, 0xCBD5D1, 0x5F6B69,
            0xF6F8F6, 0x8A9693, 0xB9C2BE, 0xFFFFFF, 0x1557D6, 0x087A4C, 0xA85400);

    private static Palette of(int... c) {
        for (int i = 0; i < c.length; i++) c[i] |= 0xFF000000;
        Palette p = new Palette();
        int i = 0;
        p.bg = c[i++]; p.card = c[i++]; p.subtle = c[i++]; p.rail = c[i++]; p.border = c[i++]; p.borderStrong = c[i++];
        p.track = c[i++]; p.trackUnavail = c[i++]; p.text = c[i++]; p.text2 = c[i++]; p.text3 = c[i++];
        p.drive = c[i++]; p.driveWash = c[i++]; p.regen = c[i++]; p.regenWash = c[i++]; p.charge = c[i++];
        p.chargeWash = c[i++]; p.limit = c[i++]; p.warning = c[i++]; p.warningWash = c[i++]; p.critical = c[i++];
        p.criticalWash = c[i++]; p.stale = c[i++]; p.staleLine = c[i++]; p.noData = c[i++]; p.activePill = c[i++];
        p.wheelFill = c[i++]; p.wheelStroke = c[i++]; p.carFill = c[i++]; p.carStroke = c[i++]; p.toggleOff = c[i++];
        p.thumb = c[i++]; p.logTx = c[i++]; p.logRx = c[i++]; p.logWarn = c[i++];
        return p;
    }
}
