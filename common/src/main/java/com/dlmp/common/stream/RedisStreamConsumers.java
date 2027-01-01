package com.dlmp.common.stream;

import io.lettuce.core.Consumer;
import io.lettuce.core.RedisBusyException;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.StreamMessage;
import io.lettuce.core.XAddArgs;
import io.lettuce.core.XAutoClaimArgs;
import io.lettuce.core.XGroupCreateArgs;
import io.lettuce.core.XReadArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.models.stream.ClaimedMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Starts one blocking consumer loop per {@link StreamEventHandler}.
 *
 * Uses a dedicated Lettuce connection so BLOCK does not stall the shared
 * cache / OTP / idempotency connection. Idle cost is one XREADGROUP per
 * handler every {@code blockMs}, plus an occasional XAUTOCLAIM.
 */
public class RedisStreamConsumers implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisStreamConsumers.class);

    private final RedisProperties redisProperties;
    private final DlmpStreamProperties streamProperties;
    private final List<StreamEventHandler> handlers;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private RedisClient client;
    private ExecutorService executor;
    private final List<StatefulRedisConnection<String, String>> connections = new ArrayList<>();

    public RedisStreamConsumers(RedisProperties redisProperties,
                                DlmpStreamProperties streamProperties,
                                List<StreamEventHandler> handlers) {
        this.redisProperties = redisProperties;
        this.streamProperties = streamProperties;
        this.handlers = handlers;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (handlers == null || handlers.isEmpty()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        client = RedisClient.create(consumerUri());
        executor = Executors.newFixedThreadPool(handlers.size(), r -> {
            Thread t = new Thread(r);
            t.setName("redis-stream-consumer");
            t.setDaemon(true);
            return t;
        });
        for (StreamEventHandler handler : handlers) {
            executor.submit(() -> runLoop(handler));
        }
        log.info("Started {} Redis Stream consumer loop(s); blockMs={} batch={}",
                handlers.size(), streamProperties.getBlockMs(), streamProperties.getBatchSize());
    }

    private void runLoop(StreamEventHandler handler) {
        Thread.currentThread().setName("redis-stream-" + handler.group());
        StatefulRedisConnection<String, String> connection = client.connect();
        synchronized (connections) {
            connections.add(connection);
        }
        RedisCommands<String, String> cmd = connection.sync();
        String consumer = consumerName();
        ensureGroups(cmd, handler);
        drainPending(cmd, handler, consumer);

        long lastClaim = 0L;
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                long now = System.currentTimeMillis();
                if (now - lastClaim >= streamProperties.getClaimIntervalMs()) {
                    claimIdle(cmd, handler, consumer);
                    lastClaim = now;
                }
                XReadArgs.StreamOffset<String>[] offsets = offsets(handler.streams(), XReadArgs.StreamOffset::lastConsumed);
                List<StreamMessage<String, String>> messages = cmd.xreadgroup(
                        Consumer.from(handler.group(), consumer),
                        XReadArgs.Builder.block(streamProperties.getBlockMs()).count(streamProperties.getBatchSize()),
                        offsets);
                if (messages != null) {
                    for (StreamMessage<String, String> message : messages) {
                        process(cmd, handler, message);
                    }
                }
            } catch (Exception e) {
                if (!running.get()) {
                    break;
                }
                log.warn("Redis Stream consumer {} error: {}", handler.group(), e.getMessage());
                sleepQuietly(2_000);
            }
        }
        try {
            connection.close();
        } catch (Exception ignored) {
            // shutting down
        }
    }

    private void drainPending(RedisCommands<String, String> cmd, StreamEventHandler handler, String consumer) {
        try {
            XReadArgs.StreamOffset<String>[] offsets = offsets(handler.streams(), key -> XReadArgs.StreamOffset.from(key, "0"));
            List<StreamMessage<String, String>> pending = cmd.xreadgroup(
                    Consumer.from(handler.group(), consumer),
                    XReadArgs.Builder.count(streamProperties.getBatchSize()),
                    offsets);
            if (pending == null) {
                return;
            }
            for (StreamMessage<String, String> message : pending) {
                process(cmd, handler, message);
            }
        } catch (Exception e) {
            log.warn("Could not drain pending records for {}: {}", handler.group(), e.getMessage());
        }
    }

    private void claimIdle(RedisCommands<String, String> cmd, StreamEventHandler handler, String consumer) {
        for (String stream : handler.streams()) {
            try {
                ClaimedMessages<String, String> claimed = cmd.xautoclaim(stream,
                        XAutoClaimArgs.Builder.xautoclaim(
                                Consumer.from(handler.group(), consumer),
                                Duration.ofMillis(streamProperties.getClaimIdleMs()),
                                "0-0")
                                .count(streamProperties.getBatchSize()));
                if (claimed == null || claimed.getMessages() == null) {
                    continue;
                }
                for (StreamMessage<String, String> message : claimed.getMessages()) {
                    process(cmd, handler, message);
                }
            } catch (Exception e) {
                log.debug("XAUTOCLAIM {} / {} skipped: {}", stream, handler.group(), e.getMessage());
            }
        }
    }

    private void process(RedisCommands<String, String> cmd, StreamEventHandler handler,
                         StreamMessage<String, String> message) {
        String stream = message.getStream();
        String id = message.getId();
        String payload = payloadOf(message);
        int attempts = Math.max(1, streamProperties.getMaxRetries());
        Exception last = null;
        for (int i = 1; i <= attempts; i++) {
            try {
                handler.onEvent(stream, id, payload);
                cmd.xack(stream, handler.group(), id);
                return;
            } catch (Exception e) {
                last = e;
                log.warn("Handler {} failed stream={} id={} attempt={}/{}: {}",
                        handler.group(), stream, id, i, attempts, e.getMessage());
                if (i < attempts) {
                    sleepQuietly(streamProperties.getRetryBackoffMs());
                }
            }
        }
        deadLetter(cmd, handler, stream, id, payload, last);
    }

    private void deadLetter(RedisCommands<String, String> cmd, StreamEventHandler handler,
                            String stream, String id, String payload, Exception error) {
        try {
            Map<String, String> body = new LinkedHashMap<>();
            body.put(DlmpStreams.FIELD_PAYLOAD, payload != null ? payload : "");
            body.put("sourceStream", stream);
            body.put("sourceId", id);
            body.put("group", handler.group());
            body.put("error", error != null && error.getMessage() != null ? error.getMessage() : "unknown");
            cmd.xadd(DlmpStreams.deadLetter(stream),
                    XAddArgs.Builder.maxlen(propertiesMaxLen()).approximateTrimming(),
                    body);
            cmd.xack(stream, handler.group(), id);
            log.error("Moved poison record stream={} id={} group={} to DLQ", stream, id, handler.group());
        } catch (Exception e) {
            log.error("Failed to dead-letter stream={} id={}: {}", stream, id, e.getMessage());
        }
    }

    private void ensureGroups(RedisCommands<String, String> cmd, StreamEventHandler handler) {
        for (String stream : handler.streams()) {
            try {
                cmd.xgroupCreate(XReadArgs.StreamOffset.from(stream, "0-0"), handler.group(),
                        XGroupCreateArgs.Builder.mkstream());
                log.info("Created consumer group {} on {}", handler.group(), stream);
            } catch (RedisBusyException e) {
                // group already exists
            } catch (RedisCommandExecutionException e) {
                if (e.getMessage() != null && e.getMessage().contains("BUSYGROUP")) {
                    continue;
                }
                throw e;
            }
        }
    }

    private RedisURI consumerUri() {
        RedisURI.Builder builder = RedisURI.builder()
                .withHost(redisProperties.getHost())
                .withPort(redisProperties.getPort())
                .withTimeout(Duration.ofMillis(streamProperties.getBlockMs() + 20_000));
        if (redisProperties.getPassword() != null && !redisProperties.getPassword().isBlank()) {
            builder.withPassword(redisProperties.getPassword().toCharArray());
        }
        if (redisProperties.getUsername() != null && !redisProperties.getUsername().isBlank()) {
            builder.withAuthentication(redisProperties.getUsername(),
                    redisProperties.getPassword() != null ? redisProperties.getPassword().toCharArray() : new char[0]);
        }
        boolean ssl = redisProperties.getSsl() != null && redisProperties.getSsl().isEnabled();
        if (ssl) {
            builder.withSsl(true);
        }
        return builder.build();
    }

    private String consumerName() {
        if (streamProperties.getConsumerName() != null && !streamProperties.getConsumerName().isBlank()) {
            return streamProperties.getConsumerName();
        }
        String render = System.getenv("RENDER_INSTANCE_ID");
        if (render != null && !render.isBlank()) {
            return render;
        }
        String host = System.getenv("HOSTNAME");
        return host != null && !host.isBlank() ? host : "consumer-1";
    }

    private static String payloadOf(StreamMessage<String, String> message) {
        Map<String, String> body = message.getBody();
        if (body == null) {
            return "";
        }
        String payload = body.get(DlmpStreams.FIELD_PAYLOAD);
        return payload != null ? payload : "";
    }

    @SuppressWarnings("unchecked")
    private static XReadArgs.StreamOffset<String>[] offsets(List<String> streams,
                                                            java.util.function.Function<String, XReadArgs.StreamOffset<String>> mapper) {
        XReadArgs.StreamOffset<String>[] offsets = new XReadArgs.StreamOffset[streams.size()];
        for (int i = 0; i < streams.size(); i++) {
            offsets[i] = mapper.apply(streams.get(i));
        }
        return offsets;
    }

    private long propertiesMaxLen() {
        return streamProperties.getMaxLen();
    }

    private static void sleepQuietly(long ms) {
        try {
            TimeUnit.MILLISECONDS.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void destroy() {
        running.set(false);
        if (executor != null) {
            executor.shutdownNow();
        }
        synchronized (connections) {
            for (StatefulRedisConnection<String, String> connection : connections) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // shutting down
                }
            }
        }
        if (client != null) {
            client.shutdown();
        }
    }
}
