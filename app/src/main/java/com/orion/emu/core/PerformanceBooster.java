package com.orion.emu.core;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PerformanceHintManager;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the phone's CPU clocks high for the game without touch input, and works out by itself how to do it.
 *
 * Android raises an app's CPU clocks only while it sees touches or a performance hint, so a game that is played with
 * a controller (or just sits in a menu) runs at a fraction of its speed. Two methods, picked automatically:
 *
 * 1. A performance hint session (Android 12+) over the game's busiest threads. The game runs in Wine processes of the
 *    same user, which Android 14+ accepts in a session; older versions or phones may refuse it.
 * 2. Idle-priority spinner threads (any Android) on the CPUs the game runs on. They never take time from the game but
 *    make those CPUs look busy, so the kernel keeps their clock high.
 *
 * In auto mode the hint session goes first. When the CPU clocks show it did not work (or it cannot be created) the
 * spinners are added; the choice is re-checked now and then. The boost never backs off by itself; only if the user
 * turns on "reduce the boost if the phone overheats" does it stop while the phone reports it is hot.
 */
public class PerformanceBooster {
    private static final String TAG = "PerformanceBooster";
    private static final int MAX_THREADS = 32;
    private static final int MAX_SPINNER_CPUS = 4;
    private static final long RESCAN_MS = 1000;
    private static final long SAMPLE_MS = 250;
    private static final long WARMUP_MS = 20_000;     // the game is still starting before this; its clocks say nothing yet
    private static final long FIRST_RECHECK_MS = 30_000;
    private static final long RECHECK_MS = 180_000;   // how often a running spinner is tested against the hint session alone
    private static final long RECHECK_WINDOW_MS = 10_000;
    private static final int RATIO_WINDOW = 32;       // samples (about 8 s) averaged before judging the clocks
    private static final int RATIO_MIN_SAMPLES = 16;
    private static final double GOOD_CLOCK_RATIO = 0.70;

    static {
        try { System.loadLibrary("orion"); } catch (Throwable t) { Log.w(TAG, "native library: " + t); }
    }

    private static native void nativeSetSpinners(int[] cpus);
    private static native int nativeScanBusyThreads(int uid, int maxThreads, int maxSpinnerCpus, int[] outTids, int[] outCpus);
    private static native void nativeResetScan();
    private static native double nativeMeasureClockRatio(int[] cpus);

    public enum Mode { OFF, AUTO, HINT, SPINNER }

    private final Context context;
    private final Mode mode;
    private final boolean thermalBackoff; // the user's choice; off by default: the boost never backs off by itself
    private final int myUid = Process.myUid();
    private final PowerManager powerManager;

    private HandlerThread thread;
    private Handler handler;
    private PerformanceHintManager.Session session;
    private int[] sessionTids = new int[0];
    private final long targetNanos = 8_333_333L; // asks for 120 fps worth of work per frame
    private long reportIntervalMs = 8;

    private long startedAt;
    private long lastScan;
    private long lastSample;
    private long lastRecheck;
    private long recheckUntil;
    private boolean hintInUse;
    private boolean spinnerWanted;
    private boolean spinnerDecided;      // the warm-up judgement has been made
    private int[] spinnerCpus = new int[0];
    private int[] busyCpus = new int[0];
    private final int[] scanTidsBuf = new int[MAX_THREADS];
    private final int[] scanCpusBuf = new int[MAX_SPINNER_CPUS];
    private double clockRatio = -1;      // average current/max clock of the CPUs the game runs on, -1 when unknown
    private final double[] ratioWindow = new double[RATIO_WINDOW];
    private int ratioCount, ratioIndex;
    private final Map<Integer, Long> previousTicks = new HashMap<>();
    private volatile boolean running;

    public PerformanceBooster(Context context, Mode mode, boolean thermalBackoff) {
        this.context = context.getApplicationContext();
        this.mode = mode;
        this.thermalBackoff = thermalBackoff;
        this.powerManager = (PowerManager)this.context.getSystemService(Context.POWER_SERVICE);
    }

    public static Mode parseMode(String value, boolean enabled) {
        if (!enabled || value == null) return enabled ? Mode.AUTO : Mode.OFF;
        switch (value.toLowerCase()) {
            case "off": return Mode.OFF;
            case "hint": return Mode.HINT;
            case "spinner": return Mode.SPINNER;
            default: return Mode.AUTO;
        }
    }

    public synchronized void start() {
        if (running || mode == Mode.OFF) return;
        running = true;
        startedAt = SystemClock.uptimeMillis();
        lastRecheck = startedAt;
        spinnerDecided = mode != Mode.AUTO;
        spinnerWanted = mode == Mode.SPINNER;
        try { nativeResetScan(); } catch (Throwable ignored) {}

        PerformanceHintManager manager = null;
        if (mode != Mode.SPINNER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager = (PerformanceHintManager)context.getSystemService(Context.PERFORMANCE_HINT_SERVICE);
            if (manager != null) {
                long preferred = manager.getPreferredUpdateRateNanos();
                if (preferred > 0) reportIntervalMs = Math.max(4, Math.min(16, preferred / 1_000_000L));
            }
        }
        final PerformanceHintManager hintManager = manager;

        thread = new HandlerThread("perf-boost", Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                try {
                    tick(hintManager);
                } catch (Throwable t) {
                    Log.w(TAG, "tick failed: " + t);
                }
                if (running) handler.postDelayed(this, reportIntervalMs);
            }
        });
        Log.d(TAG, "Started in " + mode + " mode, hint available: " + (hintManager != null));
    }

    public synchronized void stop() {
        if (!running) return;
        running = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        // The tick may be inside reportActualWorkDuration right now: closing the session under it aborts the whole app
        // in the system's performance-hint library (crash reports: "pure virtual function called", "vector out_of_range").
        // So the thread is finished first, and the session closed only after that.
        boolean tickFinished = true;
        if (thread != null) {
            thread.quitSafely();
            try { thread.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            tickFinished = !thread.isAlive();
            thread = null;
        }
        if (session != null) {
            if (tickFinished) {
                try { session.close(); } catch (Throwable ignored) {}
            }
            session = null;
        }
        setSpinners(new int[0]);
        sessionTids = new int[0];
        previousTicks.clear();
        try { nativeResetScan(); } catch (Throwable ignored) {}
        hintInUse = false;
        Log.d(TAG, "Stopped");
    }

    // ---------------------------------------------------------------------------------------------------------------

    private void tick(PerformanceHintManager manager) {
        long now = SystemClock.uptimeMillis();

        boolean allowed = boostAllowed();
        if (!allowed) {
            // Hot phone or battery saver: leave the clocks to the system.
            setSpinners(new int[0]);
            return;
        }

        if (now - lastScan >= RESCAN_MS) {
            lastScan = now;
            scanThreads();
            if (manager != null && busyThreads.length > 0 && !Arrays.equals(busyThreads, sessionTids)) {
                applyThreads(manager, busyThreads);
            }
            updateSpinnerCpus(spinnerWanted && recheckUntil == 0 && spinnerAllowedByHeat());
        }

        if (now - lastSample >= SAMPLE_MS) {
            lastSample = now;
            double sample = measureClockRatio(busyCpus);
            if (sample >= 0) {
                ratioWindow[ratioIndex] = sample;
                ratioIndex = (ratioIndex + 1) % RATIO_WINDOW;
                if (ratioCount < RATIO_WINDOW) ratioCount++;
            }
            clockRatio = averageRatio();
            decide(now);
        }

        if (session != null && hintInUse) {
            // "Late" by half a frame: the scheduler answers by raising the clocks of these threads.
            session.reportActualWorkDuration(targetNanos + targetNanos / 2);
        }
    }

    /** Only when the user chose "reduce the boost if the phone overheats"; otherwise the boost never backs off. */
    /** Average of the recent clock samples, or -1 until there are enough of them (or the clocks cannot be read). */
    private double averageRatio() {
        if (ratioCount < RATIO_MIN_SAMPLES) return -1;
        double sum = 0;
        for (int i = 0; i < ratioCount; i++) sum += ratioWindow[i];
        return sum / ratioCount;
    }

    private void resetRatioWindow() {
        ratioCount = 0;
        ratioIndex = 0;
        clockRatio = -1;
    }

    private boolean boostAllowed() {
        if (!thermalBackoff) return true;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null &&
                powerManager.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) return false;
        } catch (Throwable ignored) {}
        return true;
    }

    private boolean spinnerAllowedByHeat() {
        if (!thermalBackoff) return true;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null &&
                powerManager.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE) return false;
        } catch (Throwable ignored) {}
        return true;
    }

    /** Auto mode: decides whether the spinners are needed, from what the CPU clocks actually do. */
    private void decide(long now) {
        if (mode != Mode.AUTO) return;

        boolean hintWorks = session != null && hintInUse;
        // Judge once the game has been running a while and there are enough clock samples (or when it is clear the
        // clocks cannot be read: no samples after a long wait).
        boolean clocksUnreadable = ratioCount == 0 && now - startedAt >= WARMUP_MS + 10_000;
        if (!spinnerDecided && now - startedAt >= WARMUP_MS && (clockRatio >= 0 || clocksUnreadable || !hintWorks)) {
            spinnerDecided = true;
            if (!hintWorks) {
                spinnerWanted = true;
                Log.d(TAG, "Auto: no hint session, using spinners");
            }
            else if (clockRatio >= 0) {
                spinnerWanted = clockRatio < GOOD_CLOCK_RATIO;
                Log.d(TAG, String.format("Auto: hint session, clocks at %.0f%% of max -> spinners %s",
                    clockRatio * 100, spinnerWanted ? "on" : "off"));
            }
            else {
                // Clocks cannot be read: only Android 14+ is known to take a session over other processes.
                spinnerWanted = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
                Log.d(TAG, "Auto: clocks unreadable, spinners " + (spinnerWanted ? "on" : "off") + " by Android version");
            }
            lastRecheck = now - (RECHECK_MS - FIRST_RECHECK_MS); // the first re-check comes soon, later ones every RECHECK_MS
        }

        // Every few minutes see whether the hint session alone now keeps the clocks up, so spinners (which cost
        // battery) do not stay on for ever after a one-off bad warm-up.
        if (spinnerDecided && spinnerWanted && hintWorks && clockRatio >= 0) {
            if (recheckUntil == 0 && now - lastRecheck >= RECHECK_MS) {
                recheckUntil = now + RECHECK_WINDOW_MS;
                resetRatioWindow(); // so only samples taken without the spinners count
                updateSpinnerCpus(false);
                Log.d(TAG, "Auto: re-checking the hint session without spinners");
            }
            else if (recheckUntil != 0 && now >= recheckUntil) {
                recheckUntil = 0;
                lastRecheck = now;
                boolean good = clockRatio >= GOOD_CLOCK_RATIO;
                spinnerWanted = !good;
                Log.d(TAG, String.format("Auto: re-check clocks at %.0f%% -> spinners %s", clockRatio * 100, good ? "off" : "on"));
                updateSpinnerCpus(spinnerWanted && spinnerAllowedByHeat());
            }
        }
    }

    // --- hint session ----------------------------------------------------------------------------------------------

    private void applyThreads(PerformanceHintManager manager, int[] tids) {
        try {
            if (session != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                session.setThreads(tids);
            }
            else {
                if (session != null) session.close();
                session = manager.createHintSession(tids, targetNanos);
            }
            if (session == null) {
                hintInUse = false;
                return;
            }
            sessionTids = tids;
            hintInUse = true;
        } catch (Throwable t) {
            Log.w(TAG, "hint session refused: " + t);
            try { if (session != null) session.close(); } catch (Throwable ignored) {}
            session = null;
            hintInUse = false;
        }
    }

    // --- spinners --------------------------------------------------------------------------------------------------

    private void updateSpinnerCpus(boolean on) {
        int[] wanted = on ? busyCpus : new int[0];
        if (!Arrays.equals(wanted, spinnerCpus)) setSpinners(wanted);
    }

    private void setSpinners(int[] cpus) {
        if (Arrays.equals(cpus, spinnerCpus)) return;
        spinnerCpus = cpus;
        try {
            nativeSetSpinners(cpus);
        } catch (Throwable t) {
            Log.w(TAG, "spinners unavailable: " + t);
        }
    }

    // --- finding the game's threads and measuring the clocks ---------------------------------------------------------

    private int[] busyThreads = new int[0];

    /** The threads that used the most CPU since the last scan (across every process of our user id) and where they run. */
    private void scanThreads() {
        try {
            int packed = nativeScanBusyThreads(myUid, MAX_THREADS, MAX_SPINNER_CPUS, scanTidsBuf, scanCpusBuf);
            if (packed >= 0) {
                int tidCount = Math.min(MAX_THREADS, (packed >>> 8) & 0xffff);
                int cpuCount = Math.min(MAX_SPINNER_CPUS, packed & 0xff);
                if (!matchesPrefix(busyThreads, scanTidsBuf, tidCount)) {
                    busyThreads = Arrays.copyOf(scanTidsBuf, tidCount);
                }
                if (!matchesPrefix(busyCpus, scanCpusBuf, cpuCount)) {
                    busyCpus = Arrays.copyOf(scanCpusBuf, cpuCount);
                }
                return;
            }
        } catch (Throwable ignored) {}

        scanThreadsJavaFallback();
    }

    private static boolean matchesPrefix(int[] existing, int[] buf, int count) {
        if (existing.length != count) return false;
        for (int i = 0; i < count; i++) {
            if (existing[i] != buf[i]) return false;
        }
        return true;
    }

    private void scanThreadsJavaFallback() {
        File[] procs = new File("/proc").listFiles();
        if (procs == null) return;

        List<long[]> candidates = new ArrayList<>(); // {delta, tid, cpu}
        Map<Integer, Long> current = new HashMap<>();
        for (File proc : procs) {
            String name = proc.getName();
            if (!isNumber(name)) continue;
            int pid = Integer.parseInt(name);
            if (!sameUid(pid)) continue;
            File[] tasks = new File(proc, "task").listFiles();
            if (tasks == null) continue;
            for (File task : tasks) {
                String tn = task.getName();
                if (!isNumber(tn)) continue;
                int tid = Integer.parseInt(tn);
                long[] stat = readStat(tid, pid);
                if (stat == null) continue;
                current.put(tid, stat[0]);
                Long before = previousTicks.get(tid);
                long delta = before != null ? stat[0] - before : 0;
                if (delta > 0) candidates.add(new long[]{delta, tid, stat[1]});
            }
        }
        previousTicks.clear();
        previousTicks.putAll(current);

        candidates.sort((a, b) -> Long.compare(b[0], a[0]));
        int n = Math.min(MAX_THREADS, candidates.size());
        int[] tids = new int[n];
        Set<Integer> cpus = new HashSet<>();
        for (int i = 0; i < n; i++) {
            tids[i] = (int)candidates.get(i)[1];
            int cpu = (int)candidates.get(i)[2];
            if (cpu >= 0 && cpus.size() < MAX_SPINNER_CPUS) cpus.add(cpu);
        }
        Arrays.sort(tids);
        busyThreads = tids;

        int[] cpuList = new int[cpus.size()];
        int i = 0;
        for (int cpu : cpus) cpuList[i++] = cpu;
        Arrays.sort(cpuList);
        busyCpus = cpuList;
    }

    /** Average current/max clock of the given CPUs, or -1 when the clocks cannot be read on this phone. */
    private double measureClockRatio(int[] cpus) {
        if (cpus.length == 0) return -1;
        try {
            return nativeMeasureClockRatio(cpus);
        } catch (Throwable ignored) {}

        double sum = 0;
        int count = 0;
        for (int cpu : cpus) {
            String base = "/sys/devices/system/cpu/cpu" + cpu + "/cpufreq/";
            long cur = readLong(base + "scaling_cur_freq");
            long max = readLong(base + "cpuinfo_max_freq");
            if (max <= 0) max = readLong(base + "scaling_max_freq");
            if (cur <= 0 || max <= 0) continue;
            sum += Math.min(1.0, (double)cur / max);
            count++;
        }
        return count > 0 ? sum / count : -1;
    }

    private boolean sameUid(int pid) {
        try {
            return android.system.Os.stat("/proc/" + pid).st_uid == myUid;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isNumber(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    /** {utime + stime, last CPU} of a thread from /proc/pid/task/tid/stat, or null if it cannot be read. */
    private long[] readStat(int tid, int pid) {
        byte[] buffer = new byte[512];
        try (FileInputStream in = new FileInputStream("/proc/" + pid + "/task/" + tid + "/stat")) {
            int n = in.read(buffer);
            if (n <= 0) return null;
            String stat = new String(buffer, 0, n);
            int close = stat.lastIndexOf(')');
            if (close < 0) return null;
            String[] fields = stat.substring(close + 2).split(" ");
            // after ")": field 3 is the state, so utime (14) is index 11, stime (15) is 12, processor (39) is 36
            long ticks = Long.parseLong(fields[11]) + Long.parseLong(fields[12]);
            long cpu = fields.length > 36 ? Long.parseLong(fields[36]) : -1;
            return new long[]{ticks, cpu};
        } catch (Throwable t) {
            return null;
        }
    }

    private static long readLong(String path) {
        byte[] buffer = new byte[32];
        try (FileInputStream in = new FileInputStream(path)) {
            int n = in.read(buffer);
            if (n <= 0) return -1;
            return Long.parseLong(new String(buffer, 0, n).trim());
        } catch (Throwable t) {
            return -1;
        }
    }
}
