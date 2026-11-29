import os
import uvicorn

if __name__ == "__main__":
    uvicorn.run("infrastructure.model_simulator.app:configured_app", factory=True,
                host=os.getenv("SIMULATOR_HOST", "127.0.0.1"),
                port=int(os.getenv("SIMULATOR_PORT", "8011")), workers=1, access_log=False)
