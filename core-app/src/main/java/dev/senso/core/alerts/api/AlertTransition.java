package dev.senso.core.alerts.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Запись истории. При автоматическом открытии алерта actor отсутствует. */
public record AlertTransition(Instant at, UUID actor, String action, Map<String, Object> details) {}
