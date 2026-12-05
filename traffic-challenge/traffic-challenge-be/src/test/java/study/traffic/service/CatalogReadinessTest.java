package study.traffic.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.endpoint.ApiVersion;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.availability.ApplicationAvailabilityAutoConfiguration;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointWebExtension;
import org.springframework.boot.health.autoconfigure.actuate.endpoint.AvailabilityProbesAutoConfiguration;
import org.springframework.boot.health.autoconfigure.actuate.endpoint.HealthEndpointAutoConfiguration;
import org.springframework.boot.health.autoconfigure.application.AvailabilityHealthContributorAutoConfiguration;
import org.springframework.boot.health.autoconfigure.contributor.HealthContributorAutoConfiguration;
import org.springframework.boot.health.autoconfigure.registry.HealthContributorRegistryAutoConfiguration;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.health.registry.ReactiveHealthContributorRegistry;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import study.traffic.domain.Product;
import study.traffic.repository.ProductRepository;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogReadinessTest {
    private final ProductRepository products = mock(ProductRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ApplicationAvailabilityAutoConfiguration.class,
                    HealthContributorAutoConfiguration.class, AvailabilityHealthContributorAutoConfiguration.class,
                    HealthContributorRegistryAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
                    AvailabilityProbesAutoConfiguration.class))
            .withUserConfiguration(CatalogCache.class)
            .withBean(ProductRepository.class, () -> products)
            .withBean(JdbcTemplate.class, () -> jdbc)
            .withBean(StringRedisTemplate.class, () -> redis)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withPropertyValues("management.endpoint.health.probes.enabled=true");

    @Test
    @SuppressWarnings("unchecked")
    void readinessRequiresWarmCacheAndAcceptingTrafficWhileLivenessRemainsUp() {
        runner.withPropertyValues("traffic.cache.enabled=true",
                "management.endpoint.health.group.readiness.include=readinessState,catalogCache").run(context -> {
            assertNull(context.getStartupFailure());
            clearInvocations(redis, products, jdbc); // Ignore Spring bean initialization callbacks.
            AvailabilityChangeEvent.publish(context, LivenessState.CORRECT);
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            var endpoint = new HealthEndpointWebExtension(context.getBean(HealthContributorRegistry.class),
                    context.getBeanProvider(ReactiveHealthContributorRegistry.class).getIfAvailable(),
                    context.getBean(HealthEndpointGroups.class), Duration.ofSeconds(10));

            assertEquals(503, endpoint.health(ApiVersion.V3, WebServerNamespace.SERVER,
                    SecurityContext.NONE, "readiness").getStatus());
            assertEquals(200, endpoint.health(ApiVersion.V3, WebServerNamespace.SERVER,
                    SecurityContext.NONE, "liveness").getStatus());
            verifyNoInteractions(redis, products, jdbc);

            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(values);
            var snapshot = new CatalogCache.Snapshot(System.currentTimeMillis(),
                    List.of(new Product(1, "name", "description", 100, 200, 2, 200)));
            when(values.get(CatalogRedis.KEY)).thenReturn(new JsonMapper().writeValueAsString(snapshot));
            context.getBean(CatalogCache.class).refreshInBackground();
            clearInvocations(redis, values);
            assertEquals(200, endpoint.health(ApiVersion.V3, WebServerNamespace.SERVER,
                    SecurityContext.NONE, "readiness").getStatus());
            verifyNoInteractions(redis, values, products, jdbc);

            AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
            assertEquals(503, endpoint.health(ApiVersion.V3, WebServerNamespace.SERVER,
                    SecurityContext.NONE, "readiness").getStatus());
            assertEquals(200, endpoint.health(ApiVersion.V3, WebServerNamespace.SERVER,
                    SecurityContext.NONE, "liveness").getStatus());
        });
    }

    @Test
    void teamsWithoutCacheKeepTheirDefaultHealthGroups() {
        runner.withPropertyValues("traffic.cache.enabled=false").run(context -> {
            assertNull(context.getStartupFailure());
            clearInvocations(redis, products, jdbc);
            assertTrue(context.getBeansOfType(CatalogCache.class).isEmpty());
            assertNull(context.getBean(HealthContributorRegistry.class).getContributor("catalogCache"));
            var groups = context.getBean(HealthEndpointGroups.class);
            assertFalse(groups.get("readiness").isMember("catalogCache"));
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            assertEquals(Status.UP, context.getBean(HealthEndpoint.class).healthForPath("readiness").getStatus());
            verifyNoInteractions(redis, products, jdbc);
        });
    }
}
