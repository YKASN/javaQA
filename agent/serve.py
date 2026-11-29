from dotenv import load_dotenv
import sys
import os
from pathlib import Path
import importlib.util

root_dir = Path(__file__).resolve().parents[1]
load_dotenv(root_dir / "agent" / ".env", override=False)
agent_dir = root_dir / "agent"

for folder in [
    agent_dir,
    root_dir,
    root_dir / "data-pipeline",
    root_dir / "toolset",
]:
    folder_str = str(folder)
    if folder_str not in sys.path:
        sys.path.insert(0, folder_str)

from retrieval.compute_runtime import configure_compute_runtime
configure_compute_runtime()

spec = importlib.util.spec_from_file_location("agent_app_module", agent_dir / "app.py")
agent_app_module = importlib.util.module_from_spec(spec)
sys.modules["agent_app_module"] = agent_app_module
spec.loader.exec_module(agent_app_module)
app = agent_app_module.app

if __name__ == "__main__":
    import uvicorn
    uvicorn.run("app:app", host=os.getenv("HOST", "127.0.0.1"), port=int(os.getenv("PORT", "8000")), reload=os.getenv("DEBUG", "false").lower() == "true")
