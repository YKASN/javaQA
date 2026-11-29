import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

(Path(__file__).resolve().parents[4]/".cache/jmeter-tests").mkdir(parents=True,exist_ok=True)
