package study.traffic.client;

import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class PaymentStream {
    private static final String KEY = "payment-requests";
    private static final String GROUP = "payment-workers";
    private static final DefaultRedisScript<Long> CREATE_GROUP = new DefaultRedisScript<>("""
            local result = redis.pcall('XGROUP','CREATE',KEYS[1],ARGV[1],'0-0','MKSTREAM')
            if result.err and not string.find(result.err,'BUSYGROUP',1,true) then
                return redis.error_reply(result.err)
            end
            return 1
            """, Long.class);

    public record Delivery(RecordId recordId, UUID orderId) {}
    private final StringRedisTemplate redis;

    public PaymentStream(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
            if redis.call('EXISTS',KEYS[2]) == 1 then return 0 end
            redis.call('XADD',KEYS[1],'*','orderId',ARGV[1])
            redis.call('SET',KEYS[2],'1','EX',8)
            return 1
            """, Long.class);

    private final java.util.concurrent.ThreadPoolExecutor publisher = new java.util.concurrent.ThreadPoolExecutor(
            2, 2, 0, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(256));

    public void publishAfterCommit(UUID id) {
        // MySQL recovery covers both saturated local queues and Redis outages.
        try {
            publisher.execute(() -> {
                try {
                    publish(id);
                } catch (org.springframework.dao.DataAccessException ex) {
                    LOG.warn("Redis publish failed; pending order {} will be recovered", id, ex);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException full) {
            LOG.debug("Pending order {} deferred to recovery", id);
        }
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PaymentStream.class);

    @jakarta.annotation.PreDestroy
    void stopPublisher() {
        publisher.shutdownNow();
    }

    public void publish(UUID orderId) {
        redis.execute(PUBLISH, List.of(KEY, KEY + ":sent:" + orderId), orderId.toString());
    }

    // Return cursor, followed by alternating record IDs and order IDs.
    private static final DefaultRedisScript<List> RECOVER = new DefaultRedisScript<>("""
            local r = redis.call('XAUTOCLAIM',KEYS[1],ARGV[1],ARGV[2],2000,ARGV[3],'COUNT',ARGV[4])
            local result = {r[1]}
            for _, entry in ipairs(r[2]) do
                table.insert(result,entry[1])
                table.insert(result,entry[2][2])
            end
            return result
            """, List.class);
    private String cursor = "0-0";

    public List<Delivery> recover(String consumer, int count) {
        var reply = redis.execute(RECOVER, List.of(KEY), GROUP, consumer, cursor, String.valueOf(count));
        cursor = (String) reply.getFirst();
        var result = new ArrayList<Delivery>();
        for (int i = 1; i < reply.size(); i += 2) {
            result.add(new Delivery(RecordId.of((String) reply.get(i)),
                    UUID.fromString((String) reply.get(i + 1))));
        }
        return result;
    }

    // Call at consumer startup and after Redis group loss.
    public void ensureGroup() {
        redis.execute(CREATE_GROUP, List.of(KEY), GROUP);
    }

    public List<Delivery> readNew(String consumerName, int count) {
        var records = redis.<String, String>opsForStream().read(
                Consumer.from(GROUP, consumerName), StreamReadOptions.empty().count(count),
                StreamOffset.create(KEY, ReadOffset.lastConsumed()));
        if (records == null) return List.of();
        return records.stream().map(record -> new Delivery(record.getId(),
                UUID.fromString(record.getValue().get("orderId")))).toList();
    }

    private static final DefaultRedisScript<Long> ACK = new DefaultRedisScript<>("""
            local ack = redis.call('XACK',KEYS[1],ARGV[1],ARGV[2])
            if ack == 1 then redis.call('XDEL',KEYS[1],ARGV[2]) end
            return ack
            """, Long.class);

    // Call only after the database transaction confirming the terminal state commits.
    public void acknowledge(Delivery delivery) {
        redis.execute(ACK, List.of(KEY), GROUP, delivery.recordId().getValue());
    }
}
