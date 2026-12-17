from __future__ import annotations

import logging
import sys
from collections.abc import Sequence

from senso_emulator.config import ConfigError, load_config, parse_args
from senso_emulator.flood import run_flood
from senso_emulator.mqtt_transport import MqttTransportError
from senso_emulator.scenarios import (
    run_anomaly,
    run_discover,
    run_duplicate,
    run_malformed,
    run_normal,
    run_offline,
    run_out_of_order,
)


def main(argv: Sequence[str] | None = None) -> int:
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    try:
        args = parse_args(argv)
        config = load_config(args)
        if args.scenario == "normal":
            run_normal(config)
            return 0
        if args.scenario == "offline":
            run_offline(config)
            return 0
        if args.scenario == "anomaly":
            run_anomaly(config)
            return 0
        if args.scenario == "discover":
            run_discover(config)
            return 0
        if args.scenario == "duplicate":
            run_duplicate(config)
            return 0
        if args.scenario == "malformed":
            run_malformed(config, args.variant)
            return 0
        if args.scenario == "flood":
            try:
                run_flood(config, args.messages, args.rate)
            except KeyboardInterrupt:
                print("interrupted", file=sys.stderr)
                return 130
            return 0
        if args.scenario == "out-of-order":
            run_out_of_order(config)
            return 0
        raise ConfigError("unsupported scenario")
    except ConfigError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2
    except MqttTransportError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 3


if __name__ == "__main__":
    raise SystemExit(main())
