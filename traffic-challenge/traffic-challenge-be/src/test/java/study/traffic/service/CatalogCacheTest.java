package study.traffic.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import study.traffic.domain.Product;
import study.traffic.domain.ProductSales;
import study.traffic.domain.entity.ProductEntity;
import study.traffic.exception.BusinessException;
import study.traffic.repository.ProductRepository;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogCacheTest {
    private final ProductRepository products = mock(ProductRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CatalogRedis shared = mock(CatalogRedis.class);
    private final Clock clock = mock(Clock.class);
    private final Product product = new Product(1, "name", "description", 100, 200, 2, 200);
    private CatalogCache cache;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        when(clock.millis()).thenReturn(10000L);
        var entity = mock(ProductEntity.class);
        when(entity.toProduct()).thenReturn(product);
        when(products.findAllByOrderByIdAsc()).thenReturn(List.of(entity));
        when(jdbc.query(anyString(), any(RowMapper.class)))
                .thenReturn(List.of(Map.entry(1L, new ProductSales(2, 200))));
        cache = new CatalogCache(products, jdbc, shared, new SimpleMeterRegistry(), clock);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisOutageReusesLocalSnapshotAcrossEndpoints() {
        when(shared.read()).thenThrow(new RedisConnectionFailureException("offline"));
        assertEquals(List.of(product), cache.products());
        assertEquals(200, cache.totalSales());
        verify(products, times(1)).findAllByOrderByIdAsc();
        verify(jdbc, times(1)).query(anyString(), any(RowMapper.class));
    }

    @Test
    void freshSharedSnapshotAvoidsDatabaseReads() {
        when(shared.read()).thenReturn(new CatalogCache.Snapshot(10000, List.of(product)));
        assertEquals(List.of(product), cache.products());
        assertEquals(200, cache.totalSales());
        verifyNoInteractions(products, jdbc);
    }

    @Test
    void readinessTracksBackgroundWarmupExpiryAndRecoveryWithoutProbeIo() {
        assertEquals(Status.OUT_OF_SERVICE, cache.health().getStatus());
        verifyNoInteractions(shared, products, jdbc);

        when(shared.read()).thenReturn(new CatalogCache.Snapshot(10000, List.of(product)));
        cache.refreshInBackground();
        clearInvocations(shared, products, jdbc);
        assertEquals(Status.UP, cache.health().getStatus());

        when(clock.millis()).thenReturn(17999L);
        assertEquals(Status.UP, cache.health().getStatus());
        when(clock.millis()).thenReturn(18000L);
        assertEquals(Status.OUT_OF_SERVICE, cache.health().getStatus());
        verifyNoInteractions(shared, products, jdbc);

        when(shared.read()).thenReturn(new CatalogCache.Snapshot(18000, List.of(product)));
        cache.refreshInBackground();
        assertEquals(Status.UP, cache.health().getStatus());
    }

    @Test
    void redisOutageDoesNotBlockReadinessWhileLocalFallbackIsFresh() {
        when(shared.read()).thenThrow(new RedisConnectionFailureException("offline"));
        cache.refreshInBackground();
        assertEquals(Status.UP, cache.health().getStatus());

        when(clock.millis()).thenReturn(14000L);
        when(products.findAllByOrderByIdAsc()).thenThrow(new RuntimeException("DB down"));
        cache.refreshInBackground();
        assertEquals(Status.UP, cache.health().getStatus());
        when(clock.millis()).thenReturn(18000L);
        assertEquals(Status.OUT_OF_SERVICE, cache.health().getStatus());
    }

    @Test
    void coldCacheOwnedByOtherBeFailsFastWithoutStampede() {
        when(shared.acquire(anyString())).thenReturn(false);
        assertThrows(BusinessException.class, cache::products);
        verifyNoInteractions(products, jdbc);
    }

    @Test
    void backgroundRefreshReplacesAgingSnapshotBeforeExpiry() {
        when(shared.read()).thenReturn(new CatalogCache.Snapshot(10000, List.of(product)));
        cache.products();
        when(clock.millis()).thenReturn(14000L);
        when(shared.acquire(anyString())).thenReturn(true);
        when(shared.publish(anyString(), any())).thenReturn(true);
        cache.refreshInBackground();
        verify(shared).publish(anyString(), eq(new CatalogCache.Snapshot(14000, List.of(product))));
        verify(shared).release(anyString());
        assertEquals(List.of(product), cache.products());
    }

    @Test
    void expiredPublisherCannotInstallItsSnapshotEvenLocally() {
        when(shared.acquire(anyString())).thenReturn(true);
        when(shared.publish(anyString(), any())).thenReturn(false);
        assertThrows(BusinessException.class, cache::products);
        verify(shared).release(anyString());
    }

    @Test
    void rejectedPublisherStillDiscardsResultWhenWinnerCannotBeRead() {
        when(shared.read()).thenReturn(null).thenThrow(new RedisConnectionFailureException("offline"));
        when(shared.acquire(anyString())).thenReturn(true);
        assertThrows(BusinessException.class, cache::products);
    }

    @Test
    void newerSharedSnapshotWinsAfterLeaseExpires() {
        var newer = new Product(1, "name", "description", 100, 200, 3, 300);
        when(shared.read()).thenReturn(null)
                .thenReturn(new CatalogCache.Snapshot(10000, List.of(newer)));
        when(shared.acquire(anyString())).thenReturn(true);
        assertEquals(List.of(newer), cache.products());
    }

    @Test
    @SuppressWarnings("unchecked")
    void slowDatabaseRefreshIsNotPublishedOrServed() {
        when(shared.acquire(anyString())).thenReturn(true);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(invocation -> {
            when(clock.millis()).thenReturn(19000L);
            return List.of(Map.entry(1L, new ProductSales(2, 200)));
        });
        assertThrows(BusinessException.class, cache::products);
        verify(shared, never()).publish(anyString(), any());
    }

    @Test
    void databaseFailureDoesNotServeExpiredSnapshotAndIsRateLimited() {
        when(shared.read()).thenReturn(new CatalogCache.Snapshot(10000, List.of(product)));
        cache.products();
        when(clock.millis()).thenReturn(19000L);
        when(shared.acquire(anyString())).thenReturn(true);
        when(products.findAllByOrderByIdAsc()).thenThrow(new RuntimeException("DB down"));
        assertThrows(BusinessException.class, cache::products);
        assertThrows(BusinessException.class, cache::products);
        verify(products, times(1)).findAllByOrderByIdAsc();
    }
}
