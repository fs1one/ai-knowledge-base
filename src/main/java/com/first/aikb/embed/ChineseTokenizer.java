package com.first.aikb.embed;

import com.huaban.analysis.jieba.JiebaSegmenter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
public class ChineseTokenizer {

    /**
     * 每线程一个分词器实例。
     * <p>
     * jieba 的 JiebaSegmenter 并发下会相互阻塞——单请求 658ms 看起来还好，
     * 50 并发直接掉到 2.5 QPS、P50 17 秒，全部卡在分词这一步。
     * 字典本身是静态共享的，多实例不会重复加载。
     */
    private static final ThreadLocal<JiebaSegmenter> SEGMENTER = ThreadLocal.withInitial(JiebaSegmenter::new);

    public List<String> tokens(String text){
        List<String> out = new ArrayList<>();
        if(text == null || text.isBlank()){
            return out;
        }
        for(String word : SEGMENTER.get().sentenceProcess(text)){
            String token = word.strip().toLowerCase(Locale.ROOT);

            if(token.length() < 2){
                continue;
            }

            if(!token.matches("[\\p{IsHan}a-z0-9_]+")){
                continue;
            }
            out.add(token);
        }
        return out;
    }
}
