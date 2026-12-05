package study.traffic.client;

import java.net.ServerSocket;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import redis.embedded.RedisServer;
import static org.junit.jupiter.api.Assertions.*;

class PaymentStreamTest {
    @Test void recoveryTransfersUnackedEntryAndAckRemovesIt() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        var server = new RedisServer(port);
        server.start();
        var connection = new LettuceConnectionFactory("127.0.0.1", port);
        try {
            connection.afterPropertiesSet();
            var stream = new PaymentStream(new StringRedisTemplate(connection));
            var id = UUID.randomUUID();
            stream.publish(id);
            stream.publish(id);
            stream.ensureGroup();
            stream.ensureGroup();
            var messages = stream.readNew("first", 8);
            assertEquals(1, messages.size());
            assertEquals(id, messages.getFirst().orderId());
            assertTrue(stream.readNew("second", 8).isEmpty());
            Thread.sleep(2100);
            assertEquals(messages, stream.recover("second", 8));
            stream.acknowledge(messages.getFirst());
            assertTrue(stream.recover("second", 8).isEmpty());
            assertEquals(0L, new StringRedisTemplate(connection).opsForStream().size("payment-requests"));
        } finally {
            connection.destroy();
            server.stop();
        }
    }
}
