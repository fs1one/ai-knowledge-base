FROM python:3.11-slim

ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    HF_HUB_OFFLINE=1 \
    TRANSFORMERS_OFFLINE=1 \
    TOKENIZERS_PARALLELISM=false

WORKDIR /srv
COPY requirements.txt ./
# torch 的 +cpu 构建位于 PyTorch 官方 CPU 索引，不在 PyPI 默认索引。
RUN pip install --extra-index-url https://download.pytorch.org/whl/cpu -r requirements.txt
COPY embed_server.py llm_server.py ./
# 模型目录由 compose 以只读 volume 提供，镜像层不包含数 GB 权重。
EXPOSE 8090 8091
ENTRYPOINT ["python", "-u"]
CMD ["embed_server.py"]
