package study.traffic.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import study.traffic.domain.Product;
import study.traffic.domain.ProductSales;
import study.traffic.domain.entity.ProductEntity;
import study.traffic.repository.ProductRepository;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogCacheTest {
    @Test
    @SuppressWarnings("unchecked")
    void redisOutageUsesSingleGroupedReadAndReusesLocalSnapshotAcrossEndpoints() {
        var products = mock(ProductRepository.class);
        var jdbc = mock(JdbcTemplate.class);
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("offline"));
        var entity = mock(ProductEntity.class);
        when(entity.toProduct()).thenReturn(new Product(1, "name", "description", 100, 200, 0, 0));
        when(products.findAllByOrderByIdAsc()).thenReturn(List.of(entity));
        when(jdbc.query(anyString(), any(RowMapper.class)))
                .thenReturn(List.of(Map.entry(1L, new ProductSales(2, 200))));
        var cache = new CatalogCache(products, jdbc, redis, new SimpleMeterRegistry());
        assertEquals(2, cache.products().getFirst().approvedOrderCount());
        assertEquals(200, cache.totalSales());
        assertEquals(200, cache.products().getFirst().approvedSalesAmount());
        verify(products, times(1)).findAllByOrderByIdAsc();
        verify(jdbc, times(1)).query(anyString(), any(RowMapper.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void freshSharedSnapshotAvoidsDatabaseReads() {
        var products = mock(ProductRepository.class);
        var jdbc = mock(JdbcTemplate.class);
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var product = new Product(1, "name", "description", 100, 200, 3, 300);
        var snapshot = new CatalogCache.Snapshot(System.currentTimeMillis(), List.of(product));
        when(values.get(anyString())).thenReturn(new tools.jackson.databind.json.JsonMapper().writeValueAsString(snapshot));
        var cache = new CatalogCache(products, jdbc, redis, new SimpleMeterRegistry());
        assertEquals(List.of(product), cache.products());
        assertEquals(300, cache.totalSales());
        verifyNoInteractions(products, jdbc);
    }
}
