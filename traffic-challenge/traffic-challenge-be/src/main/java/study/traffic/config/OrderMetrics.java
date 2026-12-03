package study.traffic.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.repository.OrderRepository;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
class OrderMetrics implements MeterBinder {
    private final OrderRepository orders;
    private volatile Sample sample;

    OrderMetrics(OrderRepository orders) {
        this.orders = orders;
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler orderMetricsScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("order-metrics-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 5000, scheduler = "orderMetricsScheduler")
    void samplePendingOrders() {
        sample = new Sample(orders.countByStatus(OrderStatus.PENDING), System.nanoTime());
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("traffic.orders.pending", this, OrderMetrics::pending)
                .description("Pending orders in the shared store database")
                .register(registry);
    }

    private double pending() {
        var latest = sample;
        if (latest == null || System.nanoTime() - latest.sampledAt() > Duration.ofSeconds(20).toNanos()) {
            return Double.NaN;
        }
        return latest.count();
    }

    private record Sample(long count, long sampledAt) {}
}
