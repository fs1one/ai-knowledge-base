@echo off
setlocal
rem 仅启动两个 Windows 本地模型服务；不安装依赖、不修改系统环境变量。
rem 首次使用请自行创建虚拟环境并安装 model-server/requirements.txt，且保证 py -3 可用。
set "ROOT=%~dp0.."
if not defined EMBED_MODEL set "EMBED_MODEL=D:/mywebapps/.models/models--BAAI--bge-small-zh-v1.5"
if not defined LLM_MODEL set "LLM_MODEL=D:/mywebapps/.models/Qwen2.5-1.5B-Instruct"
set "HF_HUB_OFFLINE=1"
set "TRANSFORMERS_OFFLINE=1"
set "TOKENIZERS_PARALLELISM=false"
set "BIND_HOST=127.0.0.1"

where py >nul 2>nul
if errorlevel 1 (
  echo [错误] 未找到 Python Launcher，请先配置 py -3；本脚本不会自动安装。
  exit /b 1
)
if not exist "%EMBED_MODEL%\" (
  echo [错误] Embedding 模型目录无效：%EMBED_MODEL%
  exit /b 1
)
if not exist "%LLM_MODEL%\config.json" (
  echo [错误] LLM 模型目录无效：%LLM_MODEL%
  exit /b 1
)

echo 正在打开 Embed 8090 与 LLM 8091 两个控制台，模型加载完成后再启动 Java。
start "AIKB Embed 8090" /D "%ROOT%\model-server" py -3 embed_server.py "%EMBED_MODEL%" 8090
start "AIKB LLM 8091" /D "%ROOT%\model-server" py -3 llm_server.py "%LLM_MODEL%" 8091
endlocal
