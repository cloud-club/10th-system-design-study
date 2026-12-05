package study.traffic.service;

import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import study.traffic.client.PaymentStream;

@Component
@Slf4j
@RequiredArgsConstructor
public class PaymentConsumer {
    private final PaymentStream stream;
    private final PaymentProcessor processor;
    private final String name = UUID.randomUUID().toString();
    private final Semaphore capacity = new Semaphore(96);
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private boolean initialized;

    @Scheduled(fixedDelay = 200)
    void poll() {
        int free = capacity.availablePermits();
        if (free == 0) return;
        try {
            if (!initialized) {
                stream.ensureGroup();
                initialized = true;
            }
            for (var delivery : stream.recover(name, Math.min(16, free))) dispatch(delivery);
            free = capacity.availablePermits();
            if (free > 0) {
                for (var delivery : stream.readNew(name, Math.min(32, free))) dispatch(delivery);
            }
        } catch (org.springframework.dao.DataAccessException ex) {
            initialized = false;
            throw ex;
        }
    }

    private void dispatch(PaymentStream.Delivery delivery) {
        capacity.acquireUninterruptibly();
        workers.execute(() -> {
            try {
                handle(delivery);
            } catch (RuntimeException ex) {
                log.warn("Payment delivery {} will be retried", delivery.recordId(), ex);
            } finally {
                capacity.release();
            }
        });
    }

    void handle(PaymentStream.Delivery delivery) {
        if (processor.process(delivery.orderId()) != PaymentProcessor.Result.RETRY) {
            stream.acknowledge(delivery);
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
