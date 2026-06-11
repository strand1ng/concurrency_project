package com.hmdp.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.elasticsearch.repository.config.EnableElasticsearchRepositories;

/**
 * ES 仓库扫描配置。
 * 连接参数通过 spring.elasticsearch.uris 在 application.yaml 中配置。
 */
@Configuration
@EnableElasticsearchRepositories(basePackages = "com.hmdp.repository")
public class ElasticsearchConfig {
}
