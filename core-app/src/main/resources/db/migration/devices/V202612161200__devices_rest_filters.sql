ALTER TABLE devices.gateways ADD COLUMN registration_key uuid;

ALTER TABLE devices.gateways
    ADD CONSTRAINT uq_devices_gateway_registration UNIQUE (owner_id, registration_key);

CREATE INDEX ix_devices_status_created ON devices.devices (status, created_at DESC, id DESC);
CREATE INDEX ix_devices_connectivity_created ON devices.devices (connectivity, created_at DESC, id DESC);
CREATE INDEX ix_devices_type_created ON devices.devices (device_type, created_at DESC, id DESC);
CREATE INDEX ix_devices_name_prefix ON devices.devices (lower(name) text_pattern_ops);
CREATE INDEX ix_devices_external_id_prefix ON devices.devices (external_id varchar_pattern_ops);
