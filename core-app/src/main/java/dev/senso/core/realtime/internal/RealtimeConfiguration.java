package dev.senso.core.realtime.internal;

import dev.senso.core.shared.role.ApiRole;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Подключает настройки realtime (только роль api). */
@Configuration(proxyBeanMethods = false)
@ApiRole
@EnableConfigurationProperties(RealtimeProperties.class)
public class RealtimeConfiguration {}
