package dev.senso.core.telemetry.internal.domain;

import java.time.Instant;

/** Точка графика; для бакета value содержит среднее, для сырой точки — исходное значение. */
public record MeasurementPoint(Instant ts, double value, Double min, Double max, Long samples) {}
