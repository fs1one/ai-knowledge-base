package com.first.aikb.qa;

import com.first.aikb.entity.QaLog;
import com.first.aikb.mapper.QaLogMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.stream.Collectors;

/** 问答审计日志：延迟、token 与检索来源都从这里进入可统计的历史记录。 */
@Service
@RequiredArgsConstructor
public class QaLogService {

    private static final Logger log = LoggerFactory.getLogger(QaLogService.class);
    private final QaLogMapper mapper;

    public void record(String question, QaResult result) {
        try {
            QaLog row = new QaLog();
            row.setUserId(1L);
            row.setQuestion(question);
            // 保存模型原始输出，拒答归一和来源后缀不能覆盖排查幻觉所需的证据。
            row.setAnswer(result.rawAnswer().isEmpty() ? result.answer() : result.rawAnswer());
            row.setCitedChunkIds(result.sources().stream()
                    .map(source -> String.valueOf(source.chunkId()))
                    .collect(Collectors.joining(",")));
            row.setLatencyMs((int) Math.min(Integer.MAX_VALUE, result.elapsedMs()));
            row.setTokenIn(result.tokenIn());
            row.setTokenOut(result.tokenOut());
            mapper.insert(row);
        } catch (RuntimeException e) {
            // 日志库故障不应吞掉已经生成的答案，但必须留下明确错误供运维处理。
            log.error("问答日志落库失败：{}", e.getMessage());
        }
    }
}
