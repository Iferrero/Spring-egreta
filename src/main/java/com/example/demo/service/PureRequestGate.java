package com.example.demo.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Centralized gate for every HTTP call from this application to the Pure / Egreta REST API.
 *
 * <p>Enforces Pure's rate-limit usage policy across all controllers, sync jobs, and clients:
 * <ul>
 *   <li>Caps in-flight concurrency via a fair {@link Semaphore} ({@code app.pure.gate.max-concurrency}).</li>
 *   <li>Paces outgoing requests via a global spacing limiter ({@code app.pure.gate.max-requests-per-second}).</li>
 *   <li>Handles HTTP {@code 429} (and transient {@code 5xx}/Cloudflare challenges), honoring {@code Retry-After}
 *       in both numeric seconds and RFC 1123 HTTP-date formats, and applies a shared global pause with
 *       exponential backoff + jitter so concurrent workers back off together.</li>
 * </ul>
 */
@Component
public class PureRequestGate {

    private static final Logger log = LoggerFactory.getLogger(PureRequestGate.class);

    private static final Set<Integer> RETRYABLE_STATUS = Set.of(
            408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524, 525, 526, 527, 530
    );

    private static final long DEFAULT_MAX_RETRY_AFTER_MS = 120_000L;

    private final Semaphore permits;
    private final int maxConcurrency;
    private final double maxRequestsPerSecond;
    private final long minIntervalNanos;
    private final int maxAttempts;
    private final long baseBackoffMs;
    private final long maxBackoffMs;
    private final long maxRetryAfterMs;
    private final HttpClient sharedHttpClient;
    private final RestTemplate sharedRestTemplate;

    private final Object paceLock = new Object();
    private long nextRequestNanos = 0L;
    private final AtomicLong pausedUntilNanos = new AtomicLong(0L);

    @Autowired
    public PureRequestGate(
            @Value("${app.pure.gate.max-concurrency:4}") int maxConcurrency,
            @Value("${app.pure.gate.max-requests-per-second:15.0}") double maxRequestsPerSecond,
            @Value("${app.pure.gate.max-attempts:6}") int maxAttempts,
            @Value("${app.pure.gate.base-backoff-ms:1000}") long baseBackoffMs,
            @Value("${app.pure.gate.max-backoff-ms:60000}") long maxBackoffMs,
            @Value("${app.pure.gate.max-retry-after-ms:120000}") long maxRetryAfterMs,
            @Value("${app.pure.gate.connect-timeout-ms:15000}") int connectTimeoutMs,
            @Value("${app.pure.gate.read-timeout-ms:60000}") int readTimeoutMs) {
        this.maxConcurrency = Math.max(1, maxConcurrency);
        this.permits = new Semaphore(this.maxConcurrency, true);
        this.maxRequestsPerSecond = maxRequestsPerSecond;
        this.minIntervalNanos = maxRequestsPerSecond > 0.0
                ? Math.max(1L, Math.round(1_000_000_000.0 / maxRequestsPerSecond))
                : 0L;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.baseBackoffMs = Math.max(0L, baseBackoffMs);
        this.maxBackoffMs = Math.max(this.baseBackoffMs, maxBackoffMs);
        this.maxRetryAfterMs = Math.max(1000L, maxRetryAfterMs);

        this.sharedHttpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1000, connectTimeoutMs)))
                .build();

        JdkClientHttpRequestFactory jdkFactory = new JdkClientHttpRequestFactory(this.sharedHttpClient);
        jdkFactory.setReadTimeout(Duration.ofMillis(Math.max(1000, readTimeoutMs)));

        RestTemplate rt = new RestTemplate(new BufferingClientHttpRequestFactory(jdkFactory));
        rt.setInterceptors(List.of(new PureGateInterceptor()));
        this.sharedRestTemplate = rt;

        log.info("[Pure gate] maxConcurrency={}, maxRps={}, maxAttempts={}, baseBackoffMs={}, maxBackoffMs={}",
                this.maxConcurrency, this.maxRequestsPerSecond, this.maxAttempts, this.baseBackoffMs, this.maxBackoffMs);
    }

    /** Convenience constructor for unit tests and non-Spring fallbacks. */
    public PureRequestGate(
            int maxConcurrency,
            double maxRequestsPerSecond,
            int maxAttempts,
            long baseBackoffMs,
            long maxBackoffMs) {
        this(maxConcurrency, maxRequestsPerSecond, maxAttempts, baseBackoffMs, maxBackoffMs,
                DEFAULT_MAX_RETRY_AFTER_MS, 15_000, 60_000);
    }

    /** Fallback instance for non-Spring test contexts. */
    public static PureRequestGate createDefault() {
        return new PureRequestGate(4, 15.0, 6, 1000L, 60_000L);
    }

    public HttpClient httpClient() {
        return sharedHttpClient;
    }

    public RestTemplate restTemplate() {
        return sharedRestTemplate;
    }

    public int getMaxConcurrency() {
        return maxConcurrency;
    }

    public double getMaxRequestsPerSecond() {
        return maxRequestsPerSecond;
    }

    /**
     * Sends a {@link java.net.http.HttpRequest} using the shared {@link HttpClient}.
     */
    public HttpResponse<String> send(java.net.http.HttpRequest request) throws IOException, InterruptedException {
        return send(sharedHttpClient, request);
    }

    /**
     * Sends a {@link java.net.http.HttpRequest} through the specified {@link HttpClient}, applying
     * concurrency limits, global pacing, and HTTP 429 / {@code Retry-After} handling.
     */
    public HttpResponse<String> send(HttpClient client, java.net.http.HttpRequest request)
            throws IOException, InterruptedException {
        HttpClient targetClient = client != null ? client : sharedHttpClient;
        permits.acquire();
        try {
            IOException lastIo = null;
            HttpResponse<String> lastResponse = null;

            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                waitForGlobalPauseAndPace();
                try {
                    HttpResponse<String> resp = targetClient.send(request, HttpResponse.BodyHandlers.ofString());
                    int status = resp.statusCode();
                    boolean cloudflareChallenge = isCloudflareChallenge(
                            status,
                            resp.headers().firstValue("cf-mitigated").orElse(null),
                            resp.body()
                    );
                    if (!isRetryableStatus(status, cloudflareChallenge)) {
                        return resp;
                    }

                    lastResponse = resp;
                    lastIo = null;
                    if (attempt < maxAttempts) {
                        Optional<Long> retryAfter = parseRetryAfterMs(
                                resp.headers().firstValue("Retry-After").orElse(null),
                                maxRetryAfterMs,
                                Clock.systemUTC()
                        );
                        long delayMs = computeDelayMs(attempt, retryAfter.orElse(null));
                        pauseEveryone(delayMs, status, retryAfter.isPresent(), request.uri().getPath());
                    }
                } catch (HttpTimeoutException e) {
                    lastIo = e;
                    lastResponse = null;
                    if (attempt < maxAttempts) {
                        long delayMs = computeDelayMs(attempt, null);
                        log.warn("[Pure gate] Timeout on {} (attempt {}/{}), retrying in {} ms: {}",
                                request.uri().getPath(), attempt, maxAttempts, delayMs, e.getMessage());
                        Thread.sleep(delayMs);
                    }
                } catch (IOException e) {
                    lastIo = e;
                    lastResponse = null;
                    if (attempt < maxAttempts) {
                        long delayMs = computeDelayMs(attempt, null);
                        log.warn("[Pure gate] I/O error on {} (attempt {}/{}), retrying in {} ms: {}",
                                request.uri().getPath(), attempt, maxAttempts, delayMs, e.getMessage());
                        Thread.sleep(delayMs);
                    }
                }
            }

            if (lastResponse != null) {
                log.error("[Pure gate] Exhausted {} attempts on {} (last HTTP {})",
                        maxAttempts, request.uri().getPath(), lastResponse.statusCode());
                return lastResponse;
            }
            throw lastIo != null ? lastIo : new IOException("Pure request failed after " + maxAttempts + " attempts");
        } finally {
            permits.release();
        }
    }

    /**
     * Parses a {@code Retry-After} header (seconds or RFC 1123 HTTP-date) into milliseconds.
     */
    public static Optional<Long> parseRetryAfterMs(String headerValue) {
        return parseRetryAfterMs(headerValue, DEFAULT_MAX_RETRY_AFTER_MS, Clock.systemUTC());
    }

    static Optional<Long> parseRetryAfterMs(String headerValue, long maxRetryAfterMs, Clock clock) {
        if (headerValue == null || headerValue.isBlank()) {
            return Optional.empty();
        }
        String trimmed = headerValue.trim();
        try {
            double seconds = Double.parseDouble(trimmed);
            if (Double.isNaN(seconds) || Double.isInfinite(seconds)) {
                return Optional.empty();
            }
            long ms = Math.round(Math.max(0.0, seconds) * 1000.0);
            return Optional.of(Math.min(maxRetryAfterMs, ms));
        } catch (NumberFormatException ignored) {
            // Fall through to HTTP-date parsing
        }

        try {
            Instant retryInstant = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            long ms = Math.max(0L, Duration.between(Instant.now(clock), retryInstant).toMillis());
            return Optional.of(Math.min(maxRetryAfterMs, ms));
        } catch (DateTimeParseException ignored) {
            return Optional.empty();
        }
    }

    private void waitForGlobalPauseAndPace() throws InterruptedException {
        long waitNanos;
        synchronized (paceLock) {
            long now = System.nanoTime();
            long paused = pausedUntilNanos.get();
            long earliest = Math.max(now, Math.max(nextRequestNanos, paused));
            if (minIntervalNanos > 0L) {
                nextRequestNanos = earliest + minIntervalNanos;
            }
            waitNanos = earliest - now;
        }
        if (waitNanos > 0L) {
            TimeUnit.NANOSECONDS.sleep(waitNanos);
        }
    }

    private long computeDelayMs(int attempt, Long retryAfterMs) {
        if (retryAfterMs != null) {
            long smallJitter = retryAfterMs > 0
                    ? ThreadLocalRandom.current().nextLong(50L, 250L)
                    : 0L;
            return Math.min(maxRetryAfterMs, retryAfterMs + smallJitter);
        }
        long exp = baseBackoffMs * (1L << Math.min(attempt - 1, 10));
        long cappedBackoff = Math.min(maxBackoffMs, exp);
        long jitter = cappedBackoff > 0
                ? ThreadLocalRandom.current().nextLong(Math.max(1L, cappedBackoff / 4 + 1))
                : 0L;
        return cappedBackoff + jitter;
    }

    private void pauseEveryone(long delayMs, int status, boolean hadRetryAfter, String path) {
        long now = System.nanoTime();
        long until = now + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, delayMs));
        long previous = pausedUntilNanos.getAndAccumulate(until, Math::max);
        if (previous < until && previous <= now) {
            log.warn("[Pure gate] HTTP {} on {} ({}): pausing all Pure requests for {} ms",
                    status, path, hadRetryAfter ? "Retry-After" : "backoff", delayMs);
        }
    }

    private static boolean isRetryableStatus(int status, boolean cloudflareChallenge) {
        if (status == 403) {
            return cloudflareChallenge;
        }
        return RETRYABLE_STATUS.contains(status);
    }

    private static boolean isCloudflareChallenge(int status, String cfMitigated, String bodySnippet) {
        if (status != 403) {
            return false;
        }
        if (cfMitigated != null && cfMitigated.trim().equalsIgnoreCase("challenge")) {
            return true;
        }
        if (bodySnippet != null) {
            String lower = bodySnippet.toLowerCase(Locale.ROOT);
            return lower.contains("cloudflare") || lower.contains("just a moment");
        }
        return false;
    }

    /**
     * {@link ClientHttpRequestInterceptor} enforcing the exact same gate semantics on {@link RestTemplate}.
     */
    private class PureGateInterceptor implements ClientHttpRequestInterceptor {

        @Override
        public ClientHttpResponse intercept(
                HttpRequest request,
                byte[] body,
                ClientHttpRequestExecution execution) throws IOException {
            try {
                permits.acquire();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for Pure request gate permit", ie);
            }

            try {
                IOException lastIo = null;
                for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                    try {
                        waitForGlobalPauseAndPace();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted while waiting for Pure rate-limit window", ie);
                    }

                    ClientHttpResponse response = null;
                    try {
                        response = execution.execute(request, body);
                        int status = response.getStatusCode().value();
                        HttpHeaders headers = response.getHeaders();
                        boolean cfChallenge = false;
                        if (status == 403) {
                            String cfHeader = headers.getFirst("cf-mitigated");
                            String snippet = readBodySnippet(response);
                            cfChallenge = isCloudflareChallenge(status, cfHeader, snippet);
                        }

                        if (!isRetryableStatus(status, cfChallenge)) {
                            return response;
                        }

                        if (attempt >= maxAttempts) {
                            log.error("[Pure gate] Exhausted {} RestTemplate attempts on {} (last HTTP {})",
                                    maxAttempts, request.getURI().getPath(), status);
                            return response;
                        }

                        Optional<Long> retryAfter = parseRetryAfterMs(
                                headers.getFirst("Retry-After"),
                                maxRetryAfterMs,
                                Clock.systemUTC()
                        );
                        long delayMs = computeDelayMs(attempt, retryAfter.orElse(null));
                        pauseEveryone(delayMs, status, retryAfter.isPresent(), request.getURI().getPath());
                        response.close();
                    } catch (IOException e) {
                        if (response != null) {
                            try {
                                response.close();
                            } catch (Exception ignored) {
                            }
                        }
                        lastIo = e;
                        if (attempt >= maxAttempts) {
                            throw e;
                        }
                        long delayMs = computeDelayMs(attempt, null);
                        log.warn("[Pure gate] RestTemplate I/O error on {} (attempt {}/{}), retrying in {} ms: {}",
                                request.getURI().getPath(), attempt, maxAttempts, delayMs, e.getMessage());
                        try {
                            Thread.sleep(delayMs);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new IOException("Interrupted during Pure backoff", ie);
                        }
                    }
                }
                throw lastIo != null ? lastIo : new IOException("Pure RestTemplate request failed");
            } finally {
                permits.release();
            }
        }

        private String readBodySnippet(ClientHttpResponse response) {
            try {
                byte[] bytes = response.getBody().readNBytes(512);
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (Exception e) {
                return "";
            }
        }
    }
}
