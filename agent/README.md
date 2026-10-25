# javaQA Agent

The FastAPI Agent provides independent Fast and Thinking pipelines, trusted Snapshot/Tail Memory, enterprise retrieval, chat attachments and permission-bound citations. Deep Research execution, Research APIs and Topic summarization are removed. The default registry has no personal-library search tool.

Start from the repository root with `python -m app`; the root launcher adds component directories to Python's import path. The Agent hosts attachment APIs at `/private-files` when `ATTACHMENTS_ENABLED=true`. Shared mode uses `python -m cluster_worker relay` and `python -m cluster_worker chat`, after explicit migrations. There is no Research worker or graph checkpoint runtime.

Run `python -m pytest` from `agent/`. Tests inject controlled transports/models; they do not establish real model, parser, Milvus or native-permission acceptance. Runtime databases, credentials and model weights stay ignored.

Source access remains request-local and intersects local ACLs with native Confluence permission. Every model/release boundary revalidates trusted evidence. Personal evidence from old saved records is rejected for reuse. Browser input never supplies trusted authorization or Memory.

See [API contract](docs/API_CONTRACT.md), [Web interface](docs/interface_contract.md) and [Fast/Thinking contract](docs/chat_mode_contract.md). Dated Research design and evaluation documents describe the removed upstream product.
