package com.gio.dictate;

/** Tells speech from background noise, one 40 ms reading at a time. */
final class Vad {
    private double floor = -50;
    private boolean started;
    volatile int voiced; // readings with speech so far
    volatile int quiet;  // readings since the last speech

    /** db is the loudness of this reading, 0 is the maximum. */
    void add(double db) {
        if (!started) { floor = Math.min(db, -40); started = true; }
        // follow drops quickly and rises slowly, so speech itself never becomes the floor
        if (db < floor) floor += (db - floor) * 0.3;
        else floor = Math.min(-32, floor + 0.03);
        if (db > Math.max(floor + 10, -55)) { voiced++; quiet = 0; }
        else quiet++;
    }
}
