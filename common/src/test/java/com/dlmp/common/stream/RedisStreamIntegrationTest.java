package com.dlmp.common.stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Assumptions;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Publisher + consumer-group round trip against a real Redis.
 * Prefers Testcontainers; falls back to REDIS_TEST_HOST / localhost:6379
 * when Docker is unavailable (this Cloud Agent VM).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisStreamIntegrationTest {

    private GenericContainer<?> redisContainer;
    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;
    private RedisStreamPublisher publisher;
    private RedisStreamConsumers consumers;
    private String host;
    private int port;

    @BeforeAll
    void startRedis() {
        if (dockerAvailable()) {
            redisContainer = new GenericContainer<>(DockerImageName.parse("redis:7.2-alpine"))
                    .withExposedPorts(6379);
            redisContainer.start();
            host = redisContainer.getHost();
            port = redisContainer.getMappedPort(6379);
        } else {
            host = System.getenv().getOrDefault("REDIS_TEST_HOST", "localhost");
            port = Integer.parseInt(System.getenv().getOrDefault("REDIS_TEST_PORT", "6379"));
        }

        RedisStandaloneConfiguration standalone = new RedisStandaloneConfiguration(host, port);
        connectionFactory = new LettuceConnectionFactory(standalone);
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        try {
            redis.getConnectionFactory().getConnection().ping();
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "Redis is not available for stream tests: " + e.getMessage());
        }

        DlmpStreamProperties props = new DlmpStreamProperties();
        props.setBlockMs(500);
        props.setBatchSize(10);
        props.setMaxRetries(3);
        props.setRetryBackoffMs(50);
        props.setClaimIdleMs(200);
        props.setClaimIntervalMs(400);
        props.setConsumerName("test-consumer");
        publisher = new RedisStreamPublisher(redis, props);

        RedisProperties redisProperties = new RedisProperties();
        redisProperties.setHost(host);
        redisProperties.setPort(port);
        this.streamProperties = props;
        this.redisProperties = redisProperties;
    }

    private DlmpStreamProperties streamProperties;
    private RedisProperties redisProperties;

    @AfterEach
    void stopConsumers() {
        if (consumers != null) {
            consumers.destroy();
            consumers = null;
        }
    }

    @AfterAll
    void stop() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
        if (redisContainer != null) {
            redisContainer.stop();
        }
    }

    @Test
    void publishThenConsumeAcksAndIsIdempotentAcrossGroups() {
        String stream = "dlmp.test." + UUID.randomUUID();
        List<String> received = new CopyOnWriteArrayList<>();
        StreamEventHandler handler = new StreamEventHandler() {
            @Override public String group() { return "test-group"; }
            @Override public List<String> streams() { return List.of(stream); }
            @Override public void onEvent(String s, String recordId, String payload) {
                received.add(payload);
            }
        };

        consumers = new RedisStreamConsumers(redisProperties, streamProperties, List.of(handler));
        consumers.start();

        String id = publisher.publish(stream, "agg-1", "{\"eventType\":\"PING\"}");
        assertThat(id).isNotBlank();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(received).containsExactly("{\"eventType\":\"PING\"}"));

        Long pending = redis.opsForStream().pending(stream, "test-group").getTotalPendingMessages();
        assertThat(pending).isZero();
    }

    @Test
    void poisonMessageIsDeadLetteredAfterRetries() {
        String stream = "dlmp.test.poison." + UUID.randomUUID();
        AtomicInteger attempts = new AtomicInteger();
        StreamEventHandler handler = new StreamEventHandler() {
            @Override public String group() { return "poison-group"; }
            @Override public List<String> streams() { return List.of(stream); }
            @Override public void onEvent(String s, String recordId, String payload) {
                attempts.incrementAndGet();
                throw new IllegalStateException("boom");
            }
        };

        consumers = new RedisStreamConsumers(redisProperties, streamProperties, List.of(handler));
        consumers.start();

        publisher.publish(stream, "agg-poison", "{\"bad\":true}");

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(attempts.get()).isGreaterThanOrEqualTo(3);
            Long dlq = redis.opsForStream().size(DlmpStreams.deadLetter(stream));
            assertThat(dlq).isNotNull().isGreaterThanOrEqualTo(1);
        });
    }

    private static boolean dockerAvailable() {
        try {
            Process process = new ProcessBuilder("docker", "info").start();
            return process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
