package com.example.demo.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single door to the AI agent endpoint (app.ai.country-suggest.url), shared by every caller in the application.
 *
 * <ul>
 *   <li>At most {@code max-concurrency} requests are in flight at once, whatever job sends them. The agent answers
 *       429 when several auto-apply jobs each sent 16 requests at a time.</li>
 *   <li>On 429/502/503/504 the request is retried with exponential backoff, honouring {@code Retry-After}, and
 *       <b>every</b> caller pauses until then, not only the one that was rejected.</li>
 *   <li>When the agent cannot answer (still rate limited, timeout, connection error) {@link AiUnavailableException} is
 *       thrown instead of returning nothing, so callers can tell "the AI found nothing" from "the AI was not asked".
 *       Callers mark that on the worker thread ({@link #markUnavailableOnCurrentThread()}) so the auto-apply jobs do
 *       not record the organization as processed and retry it on the next run.</li>
 * </ul>
 */
@Component
public class AiRequestGate {

    private static final Logger log = LoggerFactory.getLogger(AiRequestGate.class);
    private static final long MAX_RETRY_AFTER_MS = 120_000;

    private static final ThreadLocal<Boolean> UNAVAILABLE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** The agent could not answer: the caller must not treat it as "no suggestion". */
    public static class AiUnavailableException extends RuntimeException {
        private final int status;

        public AiUnavailableException(String message, int status, Throwable cause) {
            super(message, cause);
            this.status = status;
        }

        /** Last HTTP status received, or 0 when there was no response (timeout, connection error, no slot). */
        public int status() {
            return status;
        }
    }

    private final Semaphore permits;
    private final int maxConcurrency;
    private final int maxAttempts;
    private final long baseBackoffMs;
    private final long maxBackoffMs;
    private final long maxWaitMs;
    /** System.nanoTime() until which nobody sends (0 = not paused). */
    private final AtomicLong pausedUntilNanos = new AtomicLong(0);

    @Autowired
    public AiRequestGate(
            @Value("${app.ai.gate.max-concurrency:4}") int maxConcurrency,
            @Value("${app.ai.gate.max-attempts:4}") int maxAttempts,
            @Value("${app.ai.gate.base-backoff-ms:2000}") long baseBackoffMs,
            @Value("${app.ai.gate.max-backoff-ms:30000}") long maxBackoffMs,
            @Value("${app.ai.gate.max-wait-ms:60000}") long maxWaitMs) {
        this.maxConcurrency = Math.max(1, maxConcurrency);
        this.permits = new Semaphore(this.maxConcurrency, true);
        this.maxAttempts = Math.max(1, maxAttempts);
        this.baseBackoffMs = Math.max(0, baseBackoffMs);
        this.maxBackoffMs = Math.max(this.baseBackoffMs, maxBackoffMs);
        this.maxWaitMs = Math.max(0, maxWaitMs);
        log.info("[AI gate] max {} concurrent calls, {} attempts, waits up to {} ms for a slot or a retry",
            this.maxConcurrency, this.maxAttempts, this.maxWaitMs);
    }

    /**
     * Longest time {@link #send} can spend waiting (for a free slot or between retries), on top of the
     * request's own timeout. Callers that wait on the result must allow at least this plus the request timeout.
     */
    public long maxWaitMs() {
        return maxWaitMs;
    }

    /**
     * Sends the request through the gate. Returns the response for 2xx and for errors that a retry would not fix
     * (e.g. 400, 401); throws {@link AiUnavailableException} when the agent could not answer.
     */
    public HttpResponse<String> send(HttpClient client, HttpRequest request) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs);

        if (!permits.tryAcquire(remainingMs(deadline), TimeUnit.MILLISECONDS)) {
            throw new AiUnavailableException("No free slot to call the AI agent within " + maxWaitMs + " ms", 0, null);
        }
        try {
            int lastStatus = 0;
            Exception lastError = null;
            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                if (!waitWhilePaused(deadline)) {
                    break; // the pause outlasts our waiting budget: don't send while the agent asked us to hold off
                }

                try {
                    HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
                    int status = resp.statusCode();
                    if (!isRetryable(status)) {
                        if (status < 200 || status >= 300) {
                            log.warn("[AI gate] HTTP {} from the AI agent (not retried): {}", status, abbreviate(resp.body()));
                        }
                        return resp;
                    }
                    lastStatus = status;
                    lastError = null;
                    long delay = retryAfterMs(resp).orElse(backoffMs(attempt));
                    pauseEveryone(delay, status);
                } catch (HttpTimeoutException e) {
                    // The agent may still be working on it: retrying would only pile more load on it.
                    throw new AiUnavailableException("AI agent did not answer within the request timeout", 0, e);
                } catch (IOException e) {
                    lastStatus = 0;
                    lastError = e;
                    log.warn("[AI gate] Error calling the AI agent (attempt {}/{}): {}", attempt, maxAttempts, e.getMessage());
                    sleepBounded(backoffMs(attempt), deadline);
                }

                if (remainingMs(deadline) <= 0) {
                    break;
                }
            }
            String what = lastStatus > 0 ? "HTTP " + lastStatus : (lastError != null ? lastError.getMessage() : "no answer");
            log.warn("[AI gate] Giving up on an AI call after retries ({}): the organization will be retried later", what);
            throw new AiUnavailableException("AI agent unavailable: " + what, lastStatus, lastError);
        } finally {
            permits.release();
        }
    }

    // -------------------------------------------------------------------------
    // Per-thread "the AI was not available" flag, read by the auto-apply jobs
    // -------------------------------------------------------------------------

    public static void markUnavailableOnCurrentThread() {
        UNAVAILABLE.set(Boolean.TRUE);
    }

    public static boolean wasUnavailableOnCurrentThread() {
        return UNAVAILABLE.get();
    }

    /** Returns the flag and clears it (worker threads are pooled, so each task must start clean). */
    public static boolean takeUnavailableFlag() {
        boolean v = UNAVAILABLE.get();
        UNAVAILABLE.remove();
        return v;
    }

    /** True when {@code t} (or one of its causes) means the AI could not answer. */
    public static boolean isUnavailable(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof AiUnavailableException || c instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            if (c.getCause() == c) break;
        }
        return false;
    }

    // -------------------------------------------------------------------------

    private static boolean isRetryable(int status) {
        return status == 429 || status == 502 || status == 503 || status == 504;
    }

    private long backoffMs(int attempt) {
        long exp = baseBackoffMs * (1L << Math.min(attempt - 1, 10));
        long capped = Math.min(maxBackoffMs, exp);
        long jitter = capped > 0 ? ThreadLocalRandom.current().nextLong(capped / 4 + 1) : 0;
        return capped + jitter;
    }

    private static java.util.Optional<Long> retryAfterMs(HttpResponse<?> resp) {
        return resp.headers().firstValue("Retry-After").flatMap(v -> {
            try {
                long seconds = Long.parseLong(v.trim());
                return java.util.Optional.of(Math.min(MAX_RETRY_AFTER_MS, Math.max(0, seconds) * 1000));
            } catch (NumberFormatException e) {
                return java.util.Optional.empty(); // HTTP-date form: fall back to our own backoff
            }
        });
    }

    private void pauseEveryone(long delayMs, int status) {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs);
        long previous = pausedUntilNanos.getAndAccumulate(until, Math::max);
        if (previous < until && previous < System.nanoTime()) {
            log.warn("[AI gate] AI agent answered HTTP {}: pausing all AI calls for {} ms", status, delayMs);
        }
    }

    /** Sleeps until the global pause ends; false when it would end after {@code deadline}. */
    private boolean waitWhilePaused(long deadline) throws InterruptedException {
        long pausedUntil = pausedUntilNanos.get();
        long wait = TimeUnit.NANOSECONDS.toMillis(pausedUntil - System.nanoTime());
        if (wait <= 0) return true;
        if (pausedUntil > deadline) return false;
        Thread.sleep(wait);
        return true;
    }

    private static void sleepBounded(long ms, long deadline) throws InterruptedException {
        long sleep = Math.min(ms, remainingMs(deadline));
        if (sleep > 0) Thread.sleep(sleep);
    }

    private static long remainingMs(long deadlineNanos) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
