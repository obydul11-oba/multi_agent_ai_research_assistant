package ai.researchworkspace.common.repository;

import java.util.Map;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

/** XADD to the Redis work streams the Python workers consume (blueprint Ch.19.1-19.3; identifiers only). */
@Repository
public class StreamPublisher {
    private final StringRedisTemplate redis;

    public StreamPublisher(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Returns the stream entry id. */
    public String publish(String stream, Map<String, String> fields) {
        MapRecord<String, String, String> record = StreamRecords.newRecord().in(stream).ofMap(fields);
        RecordId id = redis.opsForStream().add(record);
        if (id == null) {
            throw new IllegalStateException("XADD returned no id");
        }
        return id.getValue();
    }
}
