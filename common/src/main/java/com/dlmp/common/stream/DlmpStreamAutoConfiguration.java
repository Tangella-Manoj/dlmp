package com.dlmp.common.stream;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

@AutoConfiguration(after = RedisAutoConfiguration.class)
@ConditionalOnClass(RedisConnectionFactory.class)
@ConditionalOnBean(StringRedisTemplate.class)
@EnableConfigurationProperties({DlmpStreamProperties.class, RedisProperties.class})
public class DlmpStreamAutoConfiguration {

    @Bean
    public RedisStreamPublisher redisStreamPublisher(StringRedisTemplate redis, DlmpStreamProperties properties) {
        return new RedisStreamPublisher(redis, properties);
    }

    @Bean
    public RedisStreamConsumers redisStreamConsumers(RedisProperties redisProperties,
                                                     DlmpStreamProperties streamProperties,
                                                     List<StreamEventHandler> handlers) {
        return new RedisStreamConsumers(redisProperties, streamProperties, handlers);
    }
}
