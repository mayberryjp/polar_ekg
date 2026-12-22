"""Prepare QT Database records for the optional Kotlin wavelet benchmark."""

import argparse
from pathlib import Path

import numpy as np
from scipy.signal import resample_poly
import wfdb

QRS_SYMBOLS = frozenset("NLRaVFJASEj/QB!enfr")


def prepare_record(source: Path, output: Path, name: str) -> None:
    record = source / name
    header = wfdb.rdheader(str(record))
    if header.fs != 250 or header.units[0] != "mV":
        raise ValueError(f"{name}: expected a 250 Hz first lead in mV")
    annotations = wfdb.rdann(str(record), "q1c")
    events = list(zip(annotations.sample, annotations.symbol))
    if not events:
        raise ValueError(f"{name}: no annotations")

    start = max(0, int(events[0][0]) - 500)
    stop = min(header.sig_len, int(events[-1][0]) + 500)
    signal = wfdb.rdrecord(str(record), sampfrom=start, sampto=stop, channels=[0]).p_signal[:, 0]
    if not np.isfinite(signal).all():
        raise ValueError(f"{name}: non-finite ECG samples")
    samples = np.rint(resample_poly(signal, 13, 25) * 1000).astype(np.int64)
    np.savetxt(output / f"{name}.signal", samples, fmt="%d")

    rows = []
    for i, (beat, symbol) in enumerate(events):
        if symbol not in QRS_SYMBOLS or i == 0 or i + 1 == len(events):
            continue
        if events[i - 1][1] != "(" or events[i + 1][1] != ")":
            continue
        subsequent = []
        for event in events[i + 2:]:
            if event[1] in QRS_SYMBOLS:
                break
            subsequent.append(event)
        t_index = next((j for j, event in enumerate(subsequent) if event[1] == "t"), None)
        if t_index is None:
            continue
        t_end = next((position for position, kind in subsequent[t_index + 1:] if kind == ")"), None)
        if t_end is None:
            continue
        positions = [events[i - 1][0], beat, events[i + 1][0], subsequent[t_index][0], t_end]
        if not all(a < b for a, b in zip(positions, positions[1:])):
            raise ValueError(f"{name}: out-of-order waveform annotations near {beat}")
        rows.append([round((int(position) - start) * 13 / 25) for position in positions])
    if not rows:
        raise ValueError(f"{name}: no complete annotated QT intervals")
    np.savetxt(output / f"{name}.truth", rows, fmt="%d", delimiter=",")
    print(f"{name}: {len(rows)} complete annotated QT intervals")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="directory containing QTDB .hea, .dat and .q1c files")
    parser.add_argument("output", type=Path, help="directory for benchmark text files")
    parser.add_argument("records", nargs="+", help="record names, such as sel100")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for name in args.records:
        if Path(name).name != name:
            raise ValueError(f"Invalid record name: {name}")
        prepare_record(args.source, args.output, name)


if __name__ == "__main__":
    main()
