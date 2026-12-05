package study.traffic.config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.httpcomponents.hc5.PoolingHttpClientConnectionManagerMetricsBinder;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.client.RestClient;
import study.traffic.config.TrafficProperties.PaymentSettings;
import study.traffic.config.TrafficProperties.PresenceSettings;
import study.traffic.config.TrafficProperties.SnapshotSettings;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({PaymentSettings.class, SnapshotSettings.class, PresenceSettings.class})
class PaymentClientConfig {

    @Bean(destroyMethod = "close")
    PoolingHttpClientConnectionManager paymentConnectionManager(PaymentSettings settings, MeterRegistry registry) {
        ConnectionConfig connConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(settings.connectTimeout()))
                .setSocketTimeout(Timeout.of(settings.readTimeout()))
                .setTimeToLive(TimeValue.ofMinutes(2))
                .setValidateAfterInactivity(TimeValue.ofMilliseconds(500))
                .build();

        PoolingHttpClientConnectionManager manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(Math.max(16, settings.maxConnTotal()))
                .setMaxConnPerRoute(Math.max(16, settings.maxConnPerRoute()))
                .setDefaultConnectionConfig(connConfig)
                .build();

        new PoolingHttpClientConnectionManagerMetricsBinder(manager, "payment-client").bindTo(registry);
        return manager;
    }

    @Bean(destroyMethod = "close")
    CloseableHttpClient paymentHttpClient(PoolingHttpClientConnectionManager manager) {
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(2))
                .build();
        // FastAPI Uvicorn default --timeout-keep-alive is 5s; retire idle sockets at 3s to prevent half-closed resets.
        return HttpClients.custom()
                .setConnectionManager(manager)
                .setDefaultRequestConfig(requestConfig)
                .setKeepAliveStrategy((response, context) -> TimeValue.ofSeconds(3))
                .evictExpiredConnections()
                .evictIdleConnections(TimeValue.ofSeconds(3))
                .disableAutomaticRetries()
                .build();
    }

    @Bean
    RestClient paymentRestClient(RestClient.Builder builder, PaymentSettings settings, CloseableHttpClient httpClient) {
        var factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        return builder.baseUrl(settings.baseUrl()).requestFactory(factory).build();
    }

    @Bean(name = "paymentVirtualExecutor", destroyMethod = "close")
    ExecutorService paymentVirtualExecutor() {
        var threadFactory = Thread.ofVirtual().name("payment-vt-", 0).factory();
        return Executors.newThreadPerTaskExecutor(threadFactory);
    }

    @Bean(name = "snapshotTaskScheduler", defaultCandidate = false)
    ThreadPoolTaskScheduler snapshotTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("snapshot-refresh-");
        return scheduler;
    }

    @Bean(name = "presenceFlushScheduler", defaultCandidate = false)
    ThreadPoolTaskScheduler presenceFlushScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("presence-bg-");
        return scheduler;
    }

    @Bean(name = "orderRecoveryScheduler", defaultCandidate = false)
    ThreadPoolTaskScheduler orderRecoveryScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("order-recovery-");
        return scheduler;
    }
}
