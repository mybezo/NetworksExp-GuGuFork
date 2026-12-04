package com.ytdd9527.networksexpansion.core.managers;

import java.util.concurrent.atomic.LongAdder;

/**
 * Measures what the Timed Auto Crafters cost, for {@code /networks crafterstats}. Every tick of a crafter is
 * timed with {@link System#nanoTime()} and added to the kind of work it did, so the average over minutes can be
 * read, which a single {@code /sf timings} sample cannot show.
 */
public final class TimedCrafterStats {

    /** what a crafter did during one tick */
    public enum Kind {
        /** waiting before it looks at the network again */
        IDLE,
        /** counting down a running craft */
        COUNT,
        /** started a craft */
        START,
        /** delivered a craft */
        FINISH,
        /** could not start or deliver */
        FAIL
    }

    private static final int KINDS = Kind.values().length;
    private static final LongAdder[] CALLS = adders();
    private static final LongAdder[] NANOS = adders();
    private static volatile long since = System.currentTimeMillis();

    private TimedCrafterStats() {
    }

    private static LongAdder[] adders() {
        final LongAdder[] adders = new LongAdder[KINDS];
        for (int i = 0; i < KINDS; i++) {
            adders[i] = new LongAdder();
        }
        return adders;
    }

    public static void record(Kind kind, long nanos) {
        CALLS[kind.ordinal()].increment();
        NANOS[kind.ordinal()].add(nanos);
    }

    public static void reset() {
        for (int i = 0; i < KINDS; i++) {
            CALLS[i].reset();
            NANOS[i].reset();
        }
        since = System.currentTimeMillis();
    }

    public static long calls(Kind kind) {
        return CALLS[kind.ordinal()].sum();
    }

    public static long nanos(Kind kind) {
        return NANOS[kind.ordinal()].sum();
    }

    public static long totalCalls() {
        long sum = 0;
        for (LongAdder adder : CALLS) {
            sum += adder.sum();
        }
        return sum;
    }

    public static long totalNanos() {
        long sum = 0;
        for (LongAdder adder : NANOS) {
            sum += adder.sum();
        }
        return sum;
    }

    public static double seconds() {
        return (System.currentTimeMillis() - since) / 1000.0;
    }

    /** average milliseconds of one call of this kind, 0 if there was none */
    public static double averageMillis(Kind kind) {
        final long calls = calls(kind);
        return calls == 0 ? 0 : nanos(kind) / 1_000_000.0 / calls;
    }
}
