package com.first.aikb.common;

import org.springframework.stereotype.Component;

/**
 * 当前登录用户。
 * <p>
 * <b>为什么不用请求头里的 X-User-Id</b>：那是客户端可控的，拿它当授权依据等于任何人都能
 * 冒充别人读私有文档。真正的实现应从认证上下文（Session / JWT / SSO）取，且不可由请求覆盖。
 * <p>
 * 当前项目没有接认证，所以固定返回 {@link #DEMO_USER}；接 SSO 时只改这一个类，
 * 调用方（检索、上传、问答）不需要动。
 */
@Component
public class CurrentUser {

    /** 演示用户 id，与 doc.user_id 的历史数据一致。 */
    public static final long DEMO_USER = 10001L;

    private final long configured;

    public CurrentUser(org.springframework.core.env.Environment env) {
        // 演示态学生号可配；生产环境这个值必须来自认证上下文
        this.configured = Long.parseLong(env.getProperty("app.demo-student-id", String.valueOf(DEMO_USER)));
    }

    public long id() {
        // 接入认证后：return (Long) SecurityContextHolder.getContext()
        //        .getAuthentication().getPrincipal();
        return configured;
    }
}
