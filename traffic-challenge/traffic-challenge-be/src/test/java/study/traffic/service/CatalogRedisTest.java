package study.traffic.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import study.traffic.domain.Product;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogRedisTest {
    @Test
    @SuppressWarnings("unchecked")
    void serializedProductResponseCanBeReadBackAsSharedSnapshot() {
        var template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(values);
        var snapshot = new CatalogCache.Snapshot(10000,
                List.of(new Product(1, "name", "description", 100, 200, 2, 200)));
        when(values.get(CatalogRedis.KEY)).thenReturn(new JsonMapper().writeValueAsString(snapshot));
        assertEquals(snapshot, new CatalogRedis(template).read());
    }
}
