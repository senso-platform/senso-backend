-- Живые агрегаты учитывают сэмплы после границы последнего фонового обновления.
ALTER MATERIALIZED VIEW telemetry.measurements_1m SET (timescaledb.materialized_only = false);
ALTER MATERIALIZED VIEW telemetry.measurements_1h SET (timescaledb.materialized_only = false);

CREATE INDEX ON telemetry.measurements_1m (device_id, metric, bucket DESC);
CREATE INDEX ON telemetry.measurements_1h (device_id, metric, bucket DESC);
