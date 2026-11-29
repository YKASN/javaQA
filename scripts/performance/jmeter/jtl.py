"""Read content-free JTL observations with an explicit, bounded field budget."""
import csv

# Detailed source-check spans can legitimately exceed Python's 128 KiB default.
# Keep a finite limit; never silently truncate observations or omit assertions.
MAX_FIELD_BYTES = 4 * 1024 * 1024


def read_rows(path):
    previous = csv.field_size_limit()
    try:
        csv.field_size_limit(MAX_FIELD_BYTES)
        with path.open(encoding='utf-8-sig', newline='') as stream:
            return list(csv.DictReader(stream))
    finally:
        csv.field_size_limit(previous)
