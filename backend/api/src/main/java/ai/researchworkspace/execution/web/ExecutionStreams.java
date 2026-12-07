package ai.researchworkspace.execution.web;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.execution.domain.ExecutionEvent;
import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.service.ExecutionEvents;
import ai.researchworkspace.execution.service.ExecutionService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * The SSE hub of this API instance (blueprint Ch.20.12). A stream first replays {@code execution_events} after
 * {@code Last-Event-ID}, then follows new rows whenever a Redis notification arrives (or, as a fallback, on every
 * heartbeat). It sends a heartbeat comment every 15 s, re-checks authorisation every minute, and closes after a
 * terminal status. Model text is never streamed: only events that the Core wrote.
 */
@Component
class ExecutionStreams {
    static final Duration HEARTBEAT = Duration.ofSeconds(15);
    static final Duration AUTH_RECHECK = Duration.ofSeconds(60);
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);
    private static final int PAGE = 100;
    private static final Logger log = LoggerFactory.getLogger(ExecutionStreams.class);

    private final class Subscriber {
        final UUID userId;
        final UUID executionId;
        final SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
        final AtomicBoolean closed = new AtomicBoolean();
        volatile Instant lastAuthCheck = Instant.now();
        int lastSeq;

        Subscriber(UUID userId, UUID executionId, int lastSeq) {
            this.userId = userId;
            this.executionId = executionId;
            this.lastSeq = lastSeq;
        }

        void close() {
            if (closed.compareAndSet(false, true)) {
                Set<Subscriber> set = subscribers.get(executionId);
                if (set != null) {
                    set.remove(this);
                    subscribers.computeIfPresent(executionId, (k, v) -> v.isEmpty() ? null : v);
                }
                try {
                    executions.closeStream(userId);
                } catch (RuntimeException e) {
                    log.debug("could not release stream slot: {}", e.toString());
                }
            }
        }
    }

    private final Map<UUID, Set<Subscriber>> subscribers = new ConcurrentHashMap<>();
    private final ExecutionService executions;
    private final ExecutionEvents events;
    private final JsonMapper json;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sse-heartbeat");
        t.setDaemon(true);
        return t;
    });

    ExecutionStreams(ExecutionService executions, ExecutionEvents events, JsonMapper json) {
        this.executions = executions;
        this.events = events;
        this.json = json;
        events.onNotification(this::notified);
        ticker.scheduleWithFixedDelay(this::tick, HEARTBEAT.toMillis(), HEARTBEAT.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Opens a stream; the caller has checked that the user may view the execution. */
    SseEmitter open(UUID userId, UUID executionId, int lastSeq) {
        executions.openStream(userId);   // 429 TOO_MANY_STREAMS
        Subscriber s = new Subscriber(userId, executionId, lastSeq);
        s.emitter.onCompletion(s::close);
        s.emitter.onTimeout(s::close);
        s.emitter.onError(e -> s.close());
        subscribers.computeIfAbsent(executionId, k -> ConcurrentHashMap.newKeySet()).add(s);
        workers.submit(() -> flush(s));
        return s.emitter;
    }

    private void notified(UUID executionId) {
        Set<Subscriber> set = subscribers.get(executionId);
        if (set != null) {
            set.forEach(s -> workers.submit(() -> flush(s)));
        }
    }

    /** Sends every stored event after the subscriber's position, in order; closes after a terminal status. */
    private void flush(Subscriber s) {
        synchronized (s) {
            try {
                while (!s.closed.get()) {
                    List<ExecutionEvent> batch = events.after(s.executionId, s.lastSeq, PAGE);
                    if (batch.isEmpty()) {
                        return;
                    }
                    for (ExecutionEvent ev : batch) {
                        s.emitter.send(SseEmitter.event().id(Integer.toString(ev.seq())).name(ev.type())
                                .data(json.writeValueAsString(ev.payload()), MediaType.APPLICATION_JSON));
                        s.lastSeq = ev.seq();
                        if (terminal(ev)) {
                            s.emitter.complete();
                            s.close();
                            return;
                        }
                    }
                }
            } catch (IOException | IllegalStateException e) {
                s.close();   // client went away
            } catch (RuntimeException e) {
                log.warn("SSE flush failed for execution {}: {}", s.executionId, e.toString());
                s.emitter.completeWithError(e);
                s.close();
            }
        }
    }

    private void tick() {
        Instant now = Instant.now();
        subscribers.values().forEach(set -> set.forEach(s -> workers.submit(() -> {
            if (s.lastAuthCheck.plus(AUTH_RECHECK).isBefore(now)) {
                s.lastAuthCheck = now;
                try {
                    executions.requireVisible(s.userId, s.executionId);
                } catch (ApiException e) {
                    s.emitter.complete();   // access was removed: stop streaming (Ch.20.12)
                    s.close();
                    return;
                }
            }
            synchronized (s) {
                try {
                    if (!s.closed.get()) {
                        s.emitter.send(SseEmitter.event().comment("heartbeat"));
                    }
                } catch (IOException | IllegalStateException e) {
                    s.close();
                    return;
                }
            }
            flush(s);   // fallback if a notification was lost
        })));
    }

    private static boolean terminal(ExecutionEvent ev) {
        if (!ExecutionEvent.STATUS.equals(ev.type())) {
            return false;
        }
        try {
            return ExecutionStatus.valueOf(String.valueOf(ev.payload().get("status"))).terminal();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @PreDestroy
    void shutdown() {
        ticker.shutdownNow();
        subscribers.values().forEach(set -> set.forEach(s -> {
            s.emitter.complete();
            s.close();
        }));
        workers.shutdownNow();
    }
}
