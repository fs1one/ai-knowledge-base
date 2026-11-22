## 11/11 Day8

- 做了什么：新增 `LlmClient`、`QaService`、`QaResult`、`QaController`，把检索片段拼进受约束 prompt；固定拒答话术为「知识库中没有找到相关内容」。
- 模型：本地 `Qwen2.5-1.5B-Instruct`，CPU 推理；0.5B 无法稳定执行拒答与二分类规则，已淘汰。
- 取舍：1.5B 不主动输出 `[n]`，因此接口同时返回 sources 与 rawAnswer；来源行明确写「检索命中，未逐句对齐」，不把检索命中包装成答案依据。
- 踩坑：`RestClient` 的字符串编码和请求体长度曾导致中文/JSON 破坏；后续已改为 JDK HttpClient + Jackson，显式 UTF-8 与超时。
- 当天未完成：qa_log、SSE、端到端指标，后续统一在 v2/v3 收口补齐。
