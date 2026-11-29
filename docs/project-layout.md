# Project directory guide

2026-10-30 assets rename: `data-persistence/` is now `local-assets/`, with active model weights in `models/` and retained legacy inputs/volumes in `data/` and `volumes/`. No Python persistence package remains. Runtime model defaults and component configuration use the new name; old bytecode-only package/test directories, pytest cache and an empty SQLite file were deleted. Large new runtime outputs still belong on D:. Historical layout descriptions below retain their original dates.

2026-10-29 disk-space policy: new large build, runtime, download and acceptance outputs must use project-specific folders under `D:/javaqa-runtime/`. Check tool path validation before running; do not silently create large C: caches when an external path is unsupported. Existing `.cache/` contains live MySQL data, installed CUDA environments, credentials and retained inputs as well as disposable builds. It must not be deleted wholesale. Historical evidence archives and raw results remain protected; generated JMeter `html/` dashboards can be regenerated from the retained JTL and are excluded from immutable evidence archives.

Current layout after the 2026-10-25 root cleanup:

```text
javaQA/
  README.md                 Project entry and current architecture
  AGENTS.md                 Repository work rules
  .gitignore / .dockerignore
  .github/                  CI configuration
  frontend/                 Static Vue interface and frontend/.env
  backend/                  Java business/persistence backend, MyBatis/Flyway and backend/.env
  agent/                    Python computation service and agent/.env
    serve.py                Python launch entry
    requirements.txt        Shared Python runtime dependencies
    pytest.ini              Agent test configuration
    pytest-packages.ini     Retrieval/parser/storage test configuration
  toolset/                  Retrieval and tool code
  data-pipeline/            Ingestion and parsing code
  data-persistence/         Preserved legacy data/models/volumes; no active Python persistence package
  scripts/                  dev.py, start.* and performance/ (JMeter entry and smoke checks)
  infrastructure/           Independent model latency simulator
  deploy/
    compose/                infrastructure.yml / acceptance.yml / scaling.yml
    nginx/                  Static UI/reverse proxy configuration
  docs/                     Current docs and historical evidence
    archive/deployment/     Retired Dockerfiles and entrypoint, reference only
  artifacts/                Ignored local outputs, preserved rather than deleted
  .cache/                   Ignored Python/pytest working files
  .venv/                    Existing virtual environment, kept in place
```

From repository root, install Python dependencies with `python -m pip install -r agent/requirements.txt`. Start all services with `./scripts/start.ps1` (Windows) or `./scripts/start.sh` (Unix); Windows batch users can use `scripts/start.bat`. Start Python alone with `python agent/serve.py` from the root. Java and Vue commands still run in `backend/` and `frontend/`.

Run Agent tests from `agent/` with `python -m pytest`; run the shared packages from root with `python -m pytest -c agent/pytest-packages.ini -q`. Their temporary files and caches now live below `.cache/`. Existing root `outputs/` and `pytest-work/` were preserved under `artifacts/outputs/` and `.cache/pytest-work/`; historical report paths refer to their original locations and scores are unchanged.

The populated root `.env` was moved to ignored `agent/.env.root-legacy`. Missing values were merged into `agent/.env` without replacing existing component values. If a component environment already existed it was backed up as ignored `agent/.env.before-root-cleanup`. Secret values are never recorded in these docs. New runs load component environments only. Root `.env.docker.example` and obsolete docker-start scripts were removed because they described the retired two-service deployment. Archived Dockerfiles are not current runnable deployment configuration.

Compose definitions are now in `deploy/compose/`; see its README before manually using infrastructure. This cleanup does not start containers, rename/remove Docker volumes, import application data or modify the original project checkout. Existing databases, model weights and source exports remain in place. The virtual environment stays at `.venv` because moving it can invalidate installed executable paths.

The cleanup also observed a separate working-tree deletion of the 84 tracked files under the former root `eval/` directory. That directory was not in the moves/deletions executed by this root-layout cleanup, and those existing deletion changes were not restored or overwritten. Historical docs under `docs/` remain unchanged.
