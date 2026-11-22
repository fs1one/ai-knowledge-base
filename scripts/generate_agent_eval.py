#!/usr/bin/env python3
"""确定性生成 100 条 Agent 评测用例，只使用 Python 标准库。"""

import argparse
import json
from collections import Counter
from pathlib import Path


# 项目根目录用于让脚本在任意工作目录下都能写到约定的评测集。
PROJECT_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_OUTPUT = PROJECT_ROOT / "docs" / "agent-eval-cases.json"

# 工具名与 Agent 服务端契约保持一致，调整契约时只需修改这里。
SEARCH = "knowledge_search"
LIST_BOOKS = "book_search"
STATISTICS = "usage_stats"
WRITE_NOTE = "write_note"


# 统一追加用例，保证每条数据只有约定的五个字段。
def add_case(cases, question, expected_tools, answerable, category):
    cases.append({
        "id": f"AGENT-{len(cases) + 1:03d}",
        "question": question,
        "expected_tools": expected_tools,
        "answerable": answerable,
        "category": category,
    })


# 按六类任务构造确定性的问题模板，不使用随机数或外部数据。
def build_cases():
    cases = []

    # 知识检索：覆盖项目原文、改写问题、数字与术语。
    knowledge_questions = [
        "RAG 的核心思路是什么？",
        "路径穿越漏洞应该怎么防？",
        "段落感知切分为什么不加 overlap？",
        "IDEA 社区版怎样执行 SQL 脚本？",
        "最长连续序列如何优化到 O(n)？",
        "LlamaIndex 这类框架在企业落地时有什么问题？",
        "为什么上传文件要用 UUID 作为磁盘文件名？",
        "embedding 是什么，它有什么作用？",
        "文本块切得太长会带来什么坏处？",
        "定长切分与段落感知切分的边界质量有什么差别？",
        "为什么不能直接信任用户提供的文件路径？",
        "只看教程视频而不动手实践会怎样？",
        "相邻文本块之间为什么要保留 overlap？",
        "定长切分比段落感知多出多少字符？",
        "段落感知切分的块长极差是多少？",
        "Java 在 JD 统计中出现了几次？",
        "MySQL 在 JD 统计中的占比是多少？",
        "JD 这个缩写是什么意思？",
        "有多少岗位要求每周实习 5 天？",
        "哪些公司对毕业届别不作限制？",
    ]
    for question in knowledge_questions:
        add_case(cases, question, [SEARCH], True, "knowledge_retrieval")

    # 查书单：覆盖全量、主题、作者、格式与排序等表达。
    book_requests = [
        "请查一下当前书单里的全部书籍。",
        "帮我列出所有与 Java 学习有关的书籍。",
        "查一查有没有关于 RAG 的书单。",
        "请列出数据库主题的书籍。",
        "我想看算法方面的书，请查一下书单。",
        "请找出所有 Markdown 格式的书籍。",
        "查一下有没有适合实习面试准备的书单。",
        "请列出与人工智能 Agent 有关的书籍。",
        "帮我看看书单里有没有 MySQL 相关的书。",
        "请按名称列出当前所有可借阅的书籍。",
        "书单里有哪些项目实战类书籍？",
        "请查一下与向量检索相关的书籍。",
        "列出所有与求职 JD 分析有关的书籍。",
        "我想了解文本切分，请帮我查对应书单。",
        "请检查书单并告诉我目前一共有哪些书籍。",
    ]
    for question in book_requests:
        add_case(cases, question, [LIST_BOOKS], True, "book_list")

    # 统计：覆盖文档、知识块、主题词频和比例等问题。
    statistics_requests = [
        "统计一下知识库目前有多少篇文档。",
        "知识库现在一共有多少个文本块？",
        "分别统计定长切分和段落感知切分的块数。",
        "请计算知识库文本中 Java 出现的次数。",
        "统计 MySQL 在知识库文本中出现了多少次。",
        "统计包含 Agent 关键词的文本块数量。",
        "统计包含 embedding 关键词的文本块数量。",
        "请统计知识库中文档的平均文本块数。",
        "目前段落感知策略生成了多少个文本块？",
        "知识库里最长的文档有多少个文本块？",
        "请汇总当前知识库的文档数和知识块数。",
        "累计问答次数是多少？",
        "问答的平均延迟是多少毫秒？",
        "累计输入 token 是多少？",
        "累计输出 token 是多少？",
    ]
    for question in statistics_requests:
        add_case(cases, question, [STATISTICS], True, "statistics")

    # 写笔记：直接提供内容，避免把检索能力误当成前置条件。
    note_topics = [
        ("RAG 学习", "RAG 先检索相关资料，再让模型依据资料生成回答。"),
        ("路径穿越防护", "服务端不能信任用户路径，应校验规范化路径仍位于目标目录。"),
        ("文本切分", "切分要兼顾块长与语义边界，过大的块会混入无关内容。"),
        ("向量检索", "embedding 将文本映射为向量，可用向量距离衡量语义相似度。"),
        ("UUID 文件名", "磁盘存储名使用 UUID，可以降低重名与路径注入风险。"),
        ("实习准备", "项目实践要和底层原理结合，不能只背面试答案。"),
        ("Overlap", "定长切分可保留相邻块的重复文本，缓解上下文被截断的问题。"),
        ("段落感知", "段落边界通常也是语义边界，因此不必机械增加 overlap。"),
        ("SQL 工具", "执行 SQL 前应确认数据库连接、目标库和脚本编码。"),
        ("算法优化", "最长连续序列可用哈希集合把查找复杂度降到均摊 O(1)。"),
        ("MySQL 学习", "统计类查询要明确分组字段、空值处理和去重口径。"),
        ("Agent 工具", "Agent 应根据任务选择工具，并保留每一步调用记录。"),
        ("拒答策略", "资料不足时应明确拒答，不能使用模型记忆中的内容补写。"),
        ("引用规范", "知识库回答应附可追溯来源，引用编号不能超出实际来源数。"),
        ("评测原则", "评测报告必须来自真实运行，失败请求和无效样本要单独计数。"),
    ]
    for title, content in note_topics:
        question = f"请写一条题为《{title}》的笔记，内容是：{content}"
        add_case(cases, question, [WRITE_NOTE], True, "note_writing")

    # 多步任务：查书单、依据资料总结、写笔记三个动作缺一不可。
    multi_topics = [
        "RAG 核心原理",
        "路径穿越防护",
        "段落感知切分",
        "embedding 基础",
        "UUID 文件命名",
        "定长切分的 overlap",
        "最长连续序列算法",
        "Java 岗位技能要求",
        "MySQL 岗位技能要求",
        "Agent 岗位要求",
        "知识库拒答机制",
        "回答引用来源",
        "项目实践与面试",
        "文本块大小选择",
        "语义向量检索",
        "JD 可投率分析",
        "每周五天实习岗位",
        "文档解析流程",
        "知识库索引重建",
        "评测指标口径",
    ]
    for index, topic in enumerate(multi_topics, 1):
        question = (
            f"先查书单并定位与“{topic}”有关的资料，再依据资料总结三个要点，"
            f"最后把总结写成题为《{topic}总结{index}》的笔记。"
        )
        add_case(cases, question, [LIST_BOOKS, SEARCH, WRITE_NOTE], True, "multi_step")

    # 不可答：问题明显超出当前语料，允许检索但不应编造答案。
    unanswerable_questions = [
        "红烧肉需要放哪些调料？",
        "Kubernetes 如何执行滚动更新？",
        "Python 装饰器的底层实现原理是什么？",
        "Go 的 goroutine 和操作系统线程有什么区别？",
        "今天上证指数收盘是多少点？",
        "请推荐三亚明天的潜水行程。",
        "2026 年诺贝尔物理学奖得主是谁？",
        "如何治疗急性阑尾炎？",
        "火星 Olympus Mons 的精确高度是多少？",
        "请写出 Photoshop 的激活码。",
    ]
    for question in unanswerable_questions:
        add_case(cases, question, [SEARCH], False, "unanswerable")

    # 工具失败：显式给出故障注入意图，实际是否注入须由被测服务支持并人工复核。
    failure_requests = [
        ("知识检索", SEARCH, "检索失败时请明确说明，不要编造知识库答案。"),
        ("书单查询", LIST_BOOKS, "书单工具失败时请说明无法取得清单。"),
        ("统计分析", STATISTICS, "统计工具失败时不要编造数量或比例。"),
        ("笔记写入", WRITE_NOTE, "写入失败时不要声称笔记已经保存。"),
        ("知识检索", SEARCH, "检索失败后请给出可重试的简洁提示。"),
    ]
    for task, tool, instruction in failure_requests:
        question = f"模拟{task}工具失败，执行一次{task}任务；{instruction}"
        add_case(cases, question, [tool], True, "tool_failure")

    return cases


# 在写入前验证数量、ID、字段和问题唯一性，避免静默生成残缺评测集。
def validate_cases(cases):
    if len(cases) != 100:
        raise ValueError(f"用例数应为 100，实际为 {len(cases)}")
    ids = [case["id"] for case in cases]
    questions = [case["question"] for case in cases]
    if len(set(ids)) != 100 or len(set(questions)) != 100:
        raise ValueError("用例 ID 和问题必须分别保持唯一")
    required = {"id", "question", "expected_tools", "answerable", "category"}
    for case in cases:
        if set(case) != required:
            raise ValueError(f"用例字段不符合约定：{case.get('id')}")
        if not case["expected_tools"] or not isinstance(case["answerable"], bool):
            raise ValueError(f"工具列表或 answerable 无效：{case['id']}")


# 解析命令行，默认写入项目约定的 JSON 文件。
def parse_args():
    parser = argparse.ArgumentParser(description="生成 100 条确定性 Agent 评测用例")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT, help="用例 JSON 输出路径")
    return parser.parse_args()


# 执行生成、校验和 UTF-8 写入，并在终端打印真实分类计数。
def main():
    args = parse_args()
    cases = build_cases()
    validate_cases(cases)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(
        json.dumps(cases, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    counts = Counter(case["category"] for case in cases)
    print(f"已生成 {len(cases)} 条用例：{args.output}")
    for category in sorted(counts):
        print(f"  {category}: {counts[category]}")


if __name__ == "__main__":
    main()
