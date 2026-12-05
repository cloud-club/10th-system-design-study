package study.traffic.config;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import study.traffic.config.TrafficProperties.PaymentSettings;

/**
 * Dual outbound admission control exclusively for {@code POST /payments}:
 * 1) Token Bucket rate limiter to prevent initial bursts from filling FastAPI's 30s deadline queue
 * 2) Semaphore concurrency cap to bound in-flight sockets/waiters per pod
 *
 * <p>Uses {@link ReentrantLock} (non-pinning on Java 21 virtual threads) for sub-microsecond token accounting.
 */
@Component
public class PaymentPacer {
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    private final Semaphore concurrencyLimiter;
    private final double ratePerNano;
    private final double burstCapacity;
    private final ReentrantLock bucketLock = new ReentrantLock();
    private final AtomicInteger inflight = new AtomicInteger();

    private double availableTokens;
    private long lastRefillNanos;

    public PaymentPacer(PaymentSettings settings, MeterRegistry registry) {
        int maxConcurrent = Math.max(1, settings.maxConcurrentCalls());
        double ratePerSec = Math.max(1.0, settings.maxStartsPerSecondPerPod());
        double burst = Math.max(1.0, settings.burstCapacity());
        this.concurrencyLimiter = new Semaphore(maxConcurrent);
        this.ratePerNano = ratePerSec / 1_000_000_000.0;
        this.burstCapacity = burst;
        this.availableTokens = burst;
        this.lastRefillNanos = System.nanoTime();

        Gauge.builder("traffic.payment.inflight", inflight, AtomicInteger::get)
                .description("Current in-flight outbound POST /payments calls on this pod")
                .register(registry);
    }

    /**
     * Attempts to acquire both a concurrency slot and one rate-limiter token immediately without blocking.
     *
     * @return a {@link Permit} to close after {@code POST /payments} finishes, or {@code null} if throttled
     */
    public Permit tryAcquire() {
        if (!concurrencyLimiter.tryAcquire()) {
            return null;
        }
        if (!tryConsumeToken()) {
            concurrencyLimiter.release();
            return null;
        }
        inflight.incrementAndGet();
        return new Permit() {
            private boolean closed;

            @Override
            public void close() {
                if (!closed) {
                    closed = true;
                    inflight.decrementAndGet();
                    concurrencyLimiter.release();
                }
            }
        };
    }

    public int inflightCount() {
        return inflight.get();
    }

    private boolean tryConsumeToken() {
        bucketLock.lock();
        try {
            long now = System.nanoTime();
            long elapsed = now - lastRefillNanos;
            if (elapsed > 0) {
                availableTokens = Math.min(burstCapacity, availableTokens + elapsed * ratePerNano);
                lastRefillNanos = now;
            }
            if (availableTokens >= 1.0) {
                availableTokens -= 1.0;
                return true;
            }
            return false;
        } finally {
            bucketLock.unlock();
        }
    }
}
