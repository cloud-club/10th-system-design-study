package study.traffic.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

public final class TrafficProperties {
    private TrafficProperties() {}

    @ConfigurationProperties("payment")
    public record PaymentSettings(
            @DefaultValue("http://localhost:8000") String baseUrl,
            @DefaultValue("2s") Duration connectTimeout,
            @DefaultValue("35s") Duration readTimeout,
            @DefaultValue("450") int maxConnTotal,
            @DefaultValue("450") int maxConnPerRoute,
            @DefaultValue("65.0") double maxStartsPerSecondPerPod,
            @DefaultValue("20.0") double burstCapacity,
            @DefaultValue("400") int maxConcurrentCalls,
            @DefaultValue("6") int initialLeaseSeconds,
            @DefaultValue("10") int claimLeaseSeconds,
            @DefaultValue("2") int retryBackoffSeconds,
            @DefaultValue("1") int deferBackoffSeconds,
            @DefaultValue("1000") long reconciliationIntervalMs,
            @DefaultValue("100") int reconciliationBatchSize) {}

    @ConfigurationProperties("store.snapshot")
    public record SnapshotSettings(
            @DefaultValue("1000") long refreshIntervalMs,
            @DefaultValue("30000") long productRefreshIntervalMs) {}

    @ConfigurationProperties("store.presence")
    public record PresenceSettings(
            @DefaultValue("true") boolean writeBatchEnabled,
            @DefaultValue("250") long writeBatchIntervalMs,
            @DefaultValue("500") int writeBatchMaxSize,
            @DefaultValue("10000") long cleanupIntervalMs,
            @DefaultValue("2000") int cleanupBatchSize) {}
}
