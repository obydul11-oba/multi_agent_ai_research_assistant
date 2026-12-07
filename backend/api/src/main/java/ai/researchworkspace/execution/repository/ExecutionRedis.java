package ai.researchworkspace.execution.repository;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Repository;

/**
 * Redis side of execution handling (blueprint Ch.19.1 "Redis Streams for the MVP", Ch.13.3, Ch.20.12):
 * <ul>
 *   <li>{@code rw:agent-commands}: the work stream the Python workers consume (identifiers only);</li>
 *   <li>{@code rw:exec-events}: pub/sub notification that an execution has new events, so whichever API instance
 *       holds the SSE stream reads them from PostgreSQL;</li>
 *   <li>{@code rw:cancel:{id}}: cancel flag the worker may check between heartbeats;</li>
 *   <li>{@code rw:sse:{userId}}: count of open SSE streams per user.</li>
 * </ul>
 */
@Repository
public class ExecutionRedis {
    public static final String COMMAND_STREAM = "rw:agent-commands";
    public static final String EVENTS_CHANNEL = "rw:exec-events";
    private static final Duration CANCEL_TTL = Duration.ofHours(1);
    private static final Duration SLOT_TTL = Duration.ofHours(2);

    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer listeners;

    public ExecutionRedis(StringRedisTemplate redis, RedisMessageListenerContainer listeners) {
        this.redis = redis;
        this.listeners = listeners;
    }

    /** XADD; returns the stream entry id. */
    public String publishCommand(String stream, Map<String, String> fields) {
        MapRecord<String, String, String> record = StreamRecords.newRecord().in(stream).ofMap(fields);
        RecordId id = redis.opsForStream().add(record);
        if (id == null) {
            throw new IllegalStateException("XADD returned no id");
        }
        return id.getValue();
    }

    public void notifyEvents(UUID executionId) {
        redis.convertAndSend(EVENTS_CHANNEL, executionId.toString());
    }

    public void onEvents(Consumer<UUID> listener) {
        MessageListener l = (Message message, byte[] pattern) -> {
            try {
                listener.accept(UUID.fromString(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8)));
            } catch (IllegalArgumentException ignored) {
                // not ours
            }
        };
        listeners.addMessageListener(l, new ChannelTopic(EVENTS_CHANNEL));
    }

    public void setCancelFlag(UUID executionId) {
        redis.opsForValue().set("rw:cancel:" + executionId, "1", CANCEL_TTL);
    }

    /** Takes one of {@code max} stream slots for the user; false if all are taken. */
    public boolean acquireStreamSlot(UUID userId, int max) {
        String key = "rw:sse:" + userId;
        Long n = redis.opsForValue().increment(key);
        redis.expire(key, SLOT_TTL);
        if (n != null && n > max) {
            redis.opsForValue().decrement(key);
            return false;
        }
        return true;
    }

    public void releaseStreamSlot(UUID userId) {
        String key = "rw:sse:" + userId;
        Long n = redis.opsForValue().decrement(key);
        if (n != null && n <= 0) {
            redis.delete(key);
        }
    }
}
