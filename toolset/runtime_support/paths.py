"""Locations for explicit import inputs and temporary computation, not durable outputs."""
import os
from pathlib import Path

def data_dir():
    return Path(os.getenv('INGEST_INPUT_DIR', str(Path(__file__).resolve().parents[2] / '.cache/ingest-inputs'))).resolve()
