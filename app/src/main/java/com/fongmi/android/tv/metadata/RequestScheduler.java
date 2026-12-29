package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.log.AppLog;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Task;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** 按 Provider 独立的令牌桶、单并发、优先级、重试与熔断调度。 */
final class RequestScheduler {

    enum Priority {
        /** 面板候选搜索：用户主动触发，临时高于后台自动任务与普通手动刷新。 */
        PANEL(-1),
        CURRENT(0),
        MANUAL(1),
        PREFETCH(2);

        final int weight;

        Priority(int weight) {
            this.weight = weight;
        }

        boolean isHigherThan(Priority other) {
            return other != null && weight < other.weight;
        }

        static int compare(Priority first, Priority second) {
            return Integer.compare(first.weight, second.weight);
        }
    }

    interface Callback {
        void onResult(@Nullable String body, boolean failed);
    }

    private static final String TAG = "RequestScheduler";
    private static final long CONNECT_TIMEOUT_MS = 8000L;
    private static final int MAX_RETRIES = 2;
    private static final int CIRCUIT_FAILURE_THRESHOLD = 3;
    private static final long CIRCUIT_OPEN_MS = 30_000L;
    /** 取消检查分片：令牌桶与重试退避按该粒度醒来检查取消标记，避免取消后仍占住来源 lane。 */
    private static final long CANCEL_POLL_MS = 100L;

    private static final RequestScheduler INSTANCE = new RequestScheduler();

    private final Map<String, Lane> lanes = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final OkHttpClient client = OkHttp.client(CONNECT_TIMEOUT_MS);

    private RequestScheduler() {
    }

    static RequestScheduler get() {
        return INSTANCE;
    }

    void enqueue(String provider, String key, Priority priority, Request request, Callback callback) {
        if (provider == null || provider.isEmpty() || key == null || key.isEmpty() || request == null) {
            if (callback != null) callback.onResult(null, true);
            return;
        }
        Lane lane = lanes.computeIfAbsent(provider, Lane::new);
        lane.enqueue(key, priority == null ? Priority.CURRENT : priority, request, callback, sequence.getAndIncrement());
    }

    /** 取消指定 provider 下匹配单个调度键的排队与在途请求，不存在时静默返回。 */
    void cancel(String provider, String key) {
        cancelMatching(provider, key, false);
    }

    /** 取消指定 provider 下按前缀匹配的排队与在途请求，不造成回调、重试或熔断计数。 */
    void cancelPrefix(String provider, String keyPrefix) {
        cancelMatching(provider, keyPrefix, true);
    }

    private void cancelMatching(String provider, String key, boolean prefix) {
        if (provider == null || provider.isEmpty() || key == null || key.isEmpty()) return;
        Lane lane = lanes.get(provider);
        if (lane == null) return;
        lane.cancel(key, prefix);
    }

    private static String requestTag(String provider, String key) {
        return "metadata:" + provider + ":" + key;
    }

    /** 各 Provider 的稳定请求速率，避免触发公开接口限流。 */
    private static double rateFor(String provider) {
        return switch (provider == null ? "" : provider) {
            case "tmdb" -> 4.0;
            case "tvmaze" -> 2.0;
            case "anilist", "douban", "omdb" -> 0.5;
            default -> 1.0;
        };
    }

    private static long parseRetryAfter(String value) {
        if (value == null) return 0;
        String text = value.trim();
        if (text.isEmpty()) return 0;
        try {
            long seconds = Long.parseLong(text);
            return Math.max(0, Math.min(60_000L, seconds * 1000L));
        } catch (NumberFormatException ignored) {
        }
        try {
            ZonedDateTime target = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME);
            long millis = target.toInstant().toEpochMilli() - System.currentTimeMillis();
            return Math.max(0, Math.min(60_000L, millis));
        } catch (Exception e) {
            AppLog.w(TAG, "解析 Retry-After 时间失败: " + text, e);
            return 0;
        }
    }

    private static long backoffMillis(int attempt) {
        long base = Math.min(5000L, 400L * (1L << Math.max(0, attempt)));
        long jitter = (long) (Math.random() * 250.0);
        return base + jitter;
    }

    /** 可取消等待：按分片休眠并检查取消，取消或中断时返回 false，交由调用方立即退出。 */
    private static boolean waitCancellable(long millis, Job job) {
        if (job.cancelled) return false;
        long remaining = Math.max(0L, millis);
        while (remaining > 0) {
            if (job.cancelled) return false;
            long slice = Math.min(remaining, CANCEL_POLL_MS);
            try {
                Thread.sleep(slice);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            remaining -= slice;
        }
        return !job.cancelled;
    }

    private final class Lane {

        final String provider;
        final TokenBucket bucket;
        final PriorityBlockingQueue<Job> queue = new PriorityBlockingQueue<>(16, (a, b) -> {
            int compare = Priority.compare(a.priority, b.priority);
            return compare != 0 ? compare : Long.compare(a.sequence, b.sequence);
        });
        final Map<String, Job> inFlight = new HashMap<>();
        /** 已出队等待回调线程执行的 Job：取消时仍需标记，避免已取消任务继续回调。 */
        final List<Job> pendingCallbacks = new ArrayList<>();
        final Object lock = new Object();
        final Thread worker;
        volatile int consecutiveFailures;
        volatile long circuitOpenUntil;

        Lane(String provider) {
            this.provider = provider;
            double rate = rateFor(provider);
            this.bucket = new TokenBucket(rate, Math.max(1.0, Math.ceil(rate)));
            this.worker = new Thread(this::run, "metadata-" + provider);
            this.worker.setDaemon(true);
            this.worker.start();
        }

        void enqueue(String key, Priority priority, Request request, Callback callback, long seq) {
            Job job = new Job(key, priority, seq, request);
            if (callback != null) job.callbacks.add(callback);
            synchronized (lock) {
                Job existing = inFlight.get(key);
                if (existing != null) {
                    if (callback != null) existing.callbacks.add(callback);
                    raisePriority(existing, priority);
                    return;
                }
                inFlight.put(key, job);
                queue.offer(job);
            }
        }

        /** 同一请求被更高优先级调用方复用时提升排队权重，避免预取任务拖住当前观看请求。 */
        private void raisePriority(Job job, Priority priority) {
            if (priority == null || !priority.isHigherThan(job.priority)) return;
            boolean queued = queue.remove(job);
            job.priority = priority;
            if (queued) queue.offer(job);
        }

        private void run() {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Job job = queue.take();
                    if (job.cancelled) continue;
                    Outcome outcome;
                    try {
                        outcome = executeWithRetry(job);
                    } catch (Exception e) {
                        if (job.cancelled) continue;
                        AppLog.w(TAG, "调度任务执行异常: " + job.key, e);
                        outcome = Outcome.failure();
                    }
                    List<Callback> callbacks;
                    boolean cancelled;
                    synchronized (lock) {
                        if (inFlight.get(job.key) == job) inFlight.remove(job.key);
                        cancelled = job.cancelled;
                        callbacks = cancelled ? null : new ArrayList<>(job.callbacks);
                        if (!cancelled && callbacks != null && !callbacks.isEmpty()) pendingCallbacks.add(job);
                    }
                    if (cancelled || callbacks == null || callbacks.isEmpty()) continue;
                    final List<Callback> targets = callbacks;
                    final String body = outcome.body;
                    final boolean failed = !outcome.success;
                    // 回调与解析交回共享线程池执行，避免占用该来源唯一的请求 worker
                    Task.execute(() -> {
                        try {
                            for (Callback callback : targets) {
                                if (job.cancelled) return;
                                try {
                                    callback.onResult(body, failed);
                                } catch (Exception e) {
                                    AppLog.w(TAG, "调度回调执行异常: " + job.key, e);
                                }
                            }
                        } finally {
                            synchronized (lock) {
                                pendingCallbacks.remove(job);
                            }
                        }
                    });
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    AppLog.w(TAG, "调度线程循环异常: " + provider, e);
                }
            }
        }

        void cancel(String key, boolean prefix) {
            List<Call> calls = null;
            synchronized (lock) {
                Iterator<Map.Entry<String, Job>> iterator = inFlight.entrySet().iterator();
                while (iterator.hasNext()) {
                    Job job = iterator.next().getValue();
                    if (!matches(job.key, key, prefix)) continue;
                    iterator.remove();
                    job.cancelled = true;
                    queue.remove(job);
                    if (job.call != null) {
                        if (calls == null) calls = new ArrayList<>();
                        calls.add(job.call);
                    }
                }
                Iterator<Job> pendingIterator = pendingCallbacks.iterator();
                while (pendingIterator.hasNext()) {
                    Job job = pendingIterator.next();
                    if (!matches(job.key, key, prefix)) continue;
                    pendingIterator.remove();
                    job.cancelled = true;
                }
            }
            if (calls == null) return;
            for (Call call : calls) {
                try {
                    call.cancel();
                } catch (Exception e) {
                    AppLog.w(TAG, "取消请求异常: " + provider, e);
                }
            }
        }

        private boolean matches(String value, String key, boolean prefix) {
            if (value == null) return false;
            return prefix ? value.startsWith(key) : value.equals(key);
        }

        private Outcome executeWithRetry(Job job) {
            if (job.cancelled) return Outcome.failure();
            long now = System.currentTimeMillis();
            if (circuitOpenUntil > now) return Outcome.failure();
            if (circuitOpenUntil > 0 && now >= circuitOpenUntil) {
                circuitOpenUntil = 0;
                consecutiveFailures = 0;
            }
            Request request = job.request.newBuilder().tag(requestTag(provider, job.key)).build();
            Outcome last = Outcome.failure();
            int lastCode = 0;
            Exception lastError = null;
            boolean authFailure = false;
            int attempts = MAX_RETRIES + 1;
            for (int attempt = 0; attempt < attempts; attempt++) {
                if (job.cancelled) return Outcome.failure();
                boolean acquired;
                try {
                    acquired = bucket.acquire(() -> job.cancelled);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Outcome.failure();
                }
                if (!acquired || job.cancelled) return Outcome.failure();
                Response response = null;
                Call call = client.newCall(request);
                job.call = call;
                try {
                    if (job.cancelled) {
                        call.cancel();
                        return Outcome.failure();
                    }
                    response = call.execute();
                    int code = response.code();
                    String body = "";
                    ResponseBody responseBody = response.body();
                    if (responseBody != null) body = responseBody.string();
                    if (job.cancelled) return Outcome.failure();
                    if (code >= 200 && code < 300) {
                        consecutiveFailures = 0;
                        circuitOpenUntil = 0;
                        return Outcome.success(body);
                    }
                    last = Outcome.failure();
                    lastCode = code;
                    if (code == 429) {
                        if (attempt < attempts - 1) {
                            long retryAfter = parseRetryAfter(response.header("Retry-After"));
                            AppLog.w(TAG, "请求被限流: provider=" + provider + " host=" + request.url().host() + " code=429");
                            if (!waitCancellable(retryAfter > 0 ? retryAfter : backoffMillis(attempt), job)) return Outcome.failure();
                            continue;
                        }
                        break;
                    }
                    if (code >= 500) {
                        if (attempt < attempts - 1) {
                            if (!waitCancellable(backoffMillis(attempt), job)) return Outcome.failure();
                            continue;
                        }
                        break;
                    }
                    // 401/403 多为无效 Key 或拒绝访问，418/451 多为反爬拦截，直接触发本 Provider 熔断
                    if (code == 401 || code == 403 || code == 418 || code == 451) {
                        authFailure = true;
                        break;
                    }
                    AppLog.w(TAG, "请求失败: provider=" + provider + " host=" + request.url().host() + " code=" + code + " key=" + job.key);
                    return last;
                } catch (IOException e) {
                    if (job.cancelled) return Outcome.failure();
                    last = Outcome.failure();
                    lastError = e;
                    if (attempt < attempts - 1) {
                        if (!waitCancellable(backoffMillis(attempt), job)) return Outcome.failure();
                        continue;
                    }
                    break;
                } catch (Exception e) {
                    if (job.cancelled) return Outcome.failure();
                    AppLog.w(TAG, "请求执行异常: " + provider + " " + request.url().host(), e);
                    last = Outcome.failure();
                    break;
                } finally {
                    if (job.call == call) job.call = null;
                    if (response != null) {
                        try {
                            response.close();
                        } catch (Exception e) {
                            AppLog.w(TAG, "关闭响应失败: " + provider, e);
                        }
                    }
                }
            }
            if (job.cancelled) return Outcome.failure();
            boolean circuitOpened = false;
            synchronized (lock) {
                if (job.cancelled) return Outcome.failure();
                if (authFailure) consecutiveFailures = CIRCUIT_FAILURE_THRESHOLD - 1;
                consecutiveFailures++;
                if (consecutiveFailures >= CIRCUIT_FAILURE_THRESHOLD) {
                    circuitOpenUntil = System.currentTimeMillis() + CIRCUIT_OPEN_MS;
                    circuitOpened = true;
                }
            }
            if (lastCode > 0) {
                AppLog.w(TAG, "请求失败: provider=" + provider + " host=" + request.url().host() + " code=" + lastCode + " key=" + job.key);
            } else if (lastError != null) {
                AppLog.w(TAG, "请求异常: provider=" + provider + " host=" + request.url().host() + " key=" + job.key, lastError);
            }
            if (circuitOpened) AppLog.w(TAG, "来源熔断: provider=" + provider + " " + CIRCUIT_OPEN_MS + "ms");
            return last;
        }
    }

    private static final class Job {

        final String key;
        volatile Priority priority;
        final long sequence;
        final Request request;
        final List<Callback> callbacks = new ArrayList<>();
        volatile boolean cancelled;
        volatile Call call;

        Job(String key, Priority priority, long sequence, Request request) {
            this.key = key;
            this.priority = priority;
            this.sequence = sequence;
            this.request = request;
        }
    }

    private static final class Outcome {

        final boolean success;
        final String body;

        private Outcome(boolean success, String body) {
            this.success = success;
            this.body = body;
        }

        static Outcome success(String body) {
            return new Outcome(true, body == null ? "" : body);
        }

        static Outcome failure() {
            return new Outcome(false, null);
        }
    }

    static final class TokenBucket {

        private static final long WAIT_POLL_MS = 100L;
        private final double rate;
        private final double capacity;
        private double tokens;
        private long lastNanos;

        TokenBucket(double rate, double capacity) {
            this.rate = Math.max(0.01, rate);
            this.capacity = Math.max(1.0, capacity);
            this.tokens = this.capacity;
            this.lastNanos = System.nanoTime();
        }

        /** 取令牌；等待期间按分片检查取消，取消时返回 false 且不消耗令牌。 */
        boolean acquire(BooleanSupplier cancelled) throws InterruptedException {
            while (true) {
                if (cancelled != null && cancelled.getAsBoolean()) return false;
                long waitMillis;
                synchronized (this) {
                    long now = System.nanoTime();
                    double elapsed = Math.max(0, now - lastNanos) / 1_000_000_000.0;
                    lastNanos = now;
                    tokens = Math.min(capacity, tokens + elapsed * rate);
                    if (tokens >= 1.0) {
                        tokens -= 1.0;
                        return true;
                    }
                    double seconds = (1.0 - tokens) / rate;
                    waitMillis = Math.max(1L, (long) Math.ceil(seconds * 1000.0));
                }
                long remaining = waitMillis;
                while (remaining > 0) {
                    if (cancelled != null && cancelled.getAsBoolean()) return false;
                    long slice = Math.min(remaining, WAIT_POLL_MS);
                    Thread.sleep(slice);
                    remaining -= slice;
                }
                if (cancelled != null && cancelled.getAsBoolean()) return false;
            }
        }
    }
}
