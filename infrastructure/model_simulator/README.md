# Model latency simulator

Independent FastAPI process for the explicit performance profile. Receives actual retrieval TopK at authenticated `POST /v1/generate`, asynchronously waits a uniform random 3–4 seconds and returns arbitrary fixed-length synthetic text. It does not use a model SDK, call an external model, retain question/source content or store chat answers.

Start the full local profile from repository root with `./scripts/start.ps1 -Performance` or `./scripts/start.sh --performance`. The launcher generates a fresh secret for simulator/Python and enables the Java/Python benchmark path. Existing local login and retrieval/source settings are still required. No populated environment file is modified.

Standalone: export `SIMULATOR_TOKEN` (32+ random characters), then run `python -m infrastructure.model_simulator` from root. Default bind is 127.0.0.1:8011. `GET /health` exposes only delay/capacity configuration; `GET /metrics` requires the same bearer token. This initial deployment runs one asynchronous Uvicorn worker, making in-flight limits and metrics process-wide. Multiple processes would have independent limits/counters.

Request schema: `{request_id, query, top_k:[retrieved evidence objects]}`; response echoes request ID, item count, canonical TopK SHA-256, `simulated:true`, arbitrary answer, `delay_target_ms`, `delay_actual_ms`. Up to 20 items / 4 MiB per request; 1000 in-flight requests by default, with immediate 429 beyond that limit. Input text is never evaluated. Metrics expose bounded aggregate counters and a delay histogram, not content or user labels. Completed wait does not guarantee an HTTP client consumed the response.

Defaults can be changed through `.env.example` settings. Changes to response size/latency/capacity describe a different workload and should be recorded with results; Python's simulator read timeout is 15 seconds. Only loopback simulator URLs are accepted by the initial Python integration.

See [performance method](../../docs/performance-baseline.md) for real TopK integration, load generation and interpretation. This service is not a fallback for normal chat or answer-quality acceptance.
