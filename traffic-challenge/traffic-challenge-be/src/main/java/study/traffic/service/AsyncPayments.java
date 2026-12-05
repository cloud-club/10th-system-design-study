package study.traffic.service;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import study.traffic.client.PaymentClient;
import study.traffic.repository.PaymentJobStore;

/** Streams carry disposable notifications; payment_jobs is the durable outbox and lease ledger. */
@Component
@Slf4j
@ConditionalOnProperty(name = "traffic.async.enabled", havingValue = "true")
public class AsyncPayments {
    private static final String STREAM = "traffic:b:payments";
    private final PaymentJobStore jobs;
    private final OrderService orders;
    private final PaymentClient payments;
    private final StringRedisTemplate redis;
    private final Semaphore slots;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentMap<String, String> active = new ConcurrentHashMap<>();
    private String cursor = "0-0";
    private long rateWindow;
    private int starts;
    private volatile boolean stopping;

    public AsyncPayments(PaymentJobStore jobs, OrderService orders, PaymentClient payments,
                         StringRedisTemplate redis, MeterRegistry registry,
                         @Value("${traffic.async.concurrency:80}") int concurrency) {
        this.jobs = jobs; this.orders = orders; this.payments = payments; this.redis = redis;
        if (concurrency < 1) throw new IllegalArgumentException("Payment concurrency must be positive");
        slots = new Semaphore(concurrency);
        registry.gauge("traffic.payment.inflight", active, Map::size);
    }

    @Bean
    ThreadPoolTaskScheduler paymentScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("payment-dispatch-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 500, scheduler = "paymentScheduler")
    public synchronized void dispatch() {
        if (stopping) return;
        try {
            for (String id : jobs.due(128)) {
                if (jobs.publishable(id)) redis.opsForStream().add(STREAM, Map.of("orderId", id));
            }
            // Trimming notifications is safe: uncompleted work remains in MySQL and is republished.
            redis.opsForStream().trim(STREAM, 10000, true);
            var records = redis.opsForStream().read(StreamReadOptions.empty().count(128),
                    StreamOffset.create(STREAM, ReadOffset.from(cursor)));
            if (records != null) for (var record : records) {
                if (!hasCapacity()) break;
                cursor = record.getId().getValue();
                String id = String.valueOf(record.getValue().get("orderId"));
                start(id);
            }
        } catch (org.springframework.dao.DataAccessException unavailable) {
            log.debug("Redis dispatch unavailable; using durable DB outbox", unavailable);
        }
        // Also recovers trimmed notifications, Redis loss and orders whose worker died.
        for (String id : jobs.due(128)) {
            if (!hasCapacity()) break;
            start(id);
        }
    }

    private boolean hasCapacity() {
        long window = System.nanoTime() / TimeUnit.SECONDS.toNanos(1);
        if (window != rateWindow) { rateWindow = window; starts = 0; }
        return !stopping && slots.availablePermits() > 0 && starts < 20;
    }

    private void start(String id) {
        if (!slots.tryAcquire()) return;
        String owner = UUID.randomUUID().toString();
        boolean launched = false;
        try {
            if (!jobs.claim(id, owner)) return;
            starts++;
            active.put(id, owner);
            executor.submit(() -> {
                try {
                    var outcome = payments.reconcile(orders.order(UUID.fromString(id)));
                    jobs.finish(id, owner, outcome, orders);
                } catch (RuntimeException error) {
                    log.warn("Payment {} left durable for recovery", id, error);
                } finally {
                    active.remove(id, owner);
                    slots.release();
                }
            });
            launched = true;
        } finally {
            if (!launched) { active.remove(id, owner); slots.release(); }
        }
    }

    @Scheduled(fixedDelay = 2000, scheduler = "paymentScheduler")
    public void heartbeat() { active.forEach(jobs::renew); }

    @Scheduled(fixedDelay = 5000, scheduler = "paymentScheduler")
    public void recover() { if (!stopping) jobs.recoverLegacy(); }

    @PreDestroy
    public void close() throws InterruptedException {
        stopping = true;
        executor.shutdown();
        if (!executor.awaitTermination(40, TimeUnit.SECONDS)) executor.shutdownNow();
    }
}
