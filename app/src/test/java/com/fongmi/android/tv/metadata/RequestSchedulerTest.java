package com.fongmi.android.tv.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 调度器纯逻辑：面板候选优先级排序与令牌桶等待取消响应。 */
public class RequestSchedulerTest {

    @Test
    public void panelPriorityOutranksBackgroundPriorities() {
        RequestScheduler.Priority panel = RequestScheduler.Priority.PANEL;
        RequestScheduler.Priority current = RequestScheduler.Priority.CURRENT;
        RequestScheduler.Priority manual = RequestScheduler.Priority.MANUAL;
        RequestScheduler.Priority prefetch = RequestScheduler.Priority.PREFETCH;

        assertTrue(panel.isHigherThan(current));
        assertTrue(current.isHigherThan(manual));
        assertTrue(manual.isHigherThan(prefetch));
        assertFalse(current.isHigherThan(panel));
        assertFalse(panel.isHigherThan(panel));
        assertTrue(RequestScheduler.Priority.compare(panel, current) < 0);
        assertTrue(RequestScheduler.Priority.compare(current, manual) < 0);
        assertTrue(RequestScheduler.Priority.compare(manual, prefetch) < 0);
        assertEquals(0, RequestScheduler.Priority.compare(current, current));
    }

    @Test
    public void cancelledTokenWaitReturnsPromptlyWithoutConsumingToken() throws Exception {
        RequestScheduler.TokenBucket bucket = new RequestScheduler.TokenBucket(0.1, 1.0);
        assertFalse(bucket.acquire(() -> true));
        assertTrue(bucket.acquire(() -> false));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        Thread canceller = new Thread(() -> {
            try {
                Thread.sleep(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            cancelled.set(true);
        });
        canceller.setDaemon(true);
        canceller.start();

        long start = System.nanoTime();
        boolean acquired = bucket.acquire(cancelled::get);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        canceller.join(1000L);

        assertFalse(acquired);
        assertTrue("cancelled wait should exit promptly, took " + elapsedMs + "ms", elapsedMs < 1500L);
    }
}
