# 本地 Llama 配置与验证（2026-11-02）

用户选择使用 Llama。当前 `agent/.env` 的普通生成、Fast 和完整性检查均改为 `llama3.1:latest`，接口为 `http://127.0.0.1:11435/v1`。当前配置不使用外部 API 密钥；未改动身份、授权、模型网关开关或数据库配置。

## 模型与服务

- Llama3.1 8B，GGUF Q4_K_M，主体权重约 4.9 GB。
- 完整模型 digest：`46e0c10c039e019119339687c3c1757cc81b9da49709a3b3924863ba87ca666e`。
- 模型目录：`D:/javaqa-runtime/models/ollama`。
- 服务日志与验证记录：`D:/javaqa-runtime/local-model`。
- 启动：在仓库运行 `powershell.exe -NoProfile -File scripts/start-local-model.ps1`。
- 独立端口 11435，不修改其他应用使用的默认 11434 服务或用户级环境变量。
- 启动脚本设置本地模式、8192 上下文、单请求推理、最多加载一个模型、队列上限 16。这些是初始配置，不是容量验收结论。
- 下载两次遇到 EOF/TLS 超时，断点重试后成功，Ollama 完成摘要校验。未额外下载 Qwen 或其他生成模型。

## 实际验证

使用项目 `LLMClient.prepare_chat_payload` 生成请求体，独立调用本地 OpenAI 兼容接口；未启动应用或绕过应用权限接口。

| 检查 | 结果 |
| --- | --- |
| 配置加载 | 主模型、Fast、完整性检查均指向本地 Llama，无外部 API 密钥 |
| 普通生成 | 返回 `LOCAL_OK` |
| 流式输出 | 返回 `STREAM_OK`，收到 `[DONE]` |
| 工具调用 | 返回 `add_numbers`，参数为 `a=2,b=3` |
| GPU 运行 | `/api/ps` 报告模型全部驻留 GPU，size/size_vram 均为 6,278,342,656 字节，上下文 8192 |
| 首次加载 | 首次请求约 43.24 秒，包含冷加载；不是稳定延迟基准 |
| 启动脚本 | Windows PowerShell 5.1 启动及重复调用检查通过 |

原始结果：`D:/javaqa-runtime/local-model/verification.json`。这证明本地模型接口可用，不代表真实知识库问答质量、Thinking 完整流程或高并发验收。Llama3.1 无独立原生思考开关，已关闭原供应商思考参数；产品 Thinking 编排未修改。

## 停机边界

只启动了本地模型服务。应用端口 5173/8080/8000、索引和缓存端口 19539/26379 未监听；检查时 Docker Engine 未运行。未建库、未创建索引、未拉取 Confluence、未导入文档。CLEAN-ONLY 的无业务库、无活动语料状态继续适用。

未来启用模型保护网关时，需要另行配置 Java provider URL、模型名单和相应配额契约；本次未开启该功能。重新启用应用仍需用户明确指示初始化。
