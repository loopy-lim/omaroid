package dev.loopy.desktop;

import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Bounds cooperative actor retirement without treating timeout or exit as clean. */
final class AndroidInsideRetirement {
    private AndroidInsideRetirement() { }
    static boolean await(BooleanSupplier drained, BooleanSupplier clean,
                         LongSupplier clock, LongConsumer pause, long timeout) {
        if (timeout < 0) throw new IllegalArgumentException("inside-retirement-bound");
        long begin = clock.getAsLong();
        if (begin < 0 || timeout > Long.MAX_VALUE - begin)
            throw new IllegalArgumentException("inside-retirement-clock");
        long deadline = begin + timeout;
        while (!drained.getAsBoolean()) {
            long now = clock.getAsLong();
            if (now < begin || now >= deadline) return false;
            pause.accept(Math.min(20, deadline - now));
        }
        return clean.getAsBoolean();
    }
}
