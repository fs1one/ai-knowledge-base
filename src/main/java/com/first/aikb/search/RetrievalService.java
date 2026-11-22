package com.first.aikb.search;

import java.util.List;

/**
 * 检索统一入口：内存向量与 ES 混合检索都实现它，问答和 Agent 不需要感知底层切换。
 */
public interface RetrievalService {

    List<SearchHit> search(String question, int topK);
}
