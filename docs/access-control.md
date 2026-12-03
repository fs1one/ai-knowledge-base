# 文档级权限：过滤必须发生在检索阶段

> 企业知识库的硬需求：不同人看到不同文档。
> 这一条做错的方式很隐蔽——**展示时裁剪**看起来能用，实际是泄漏加体验双输。

## 三档可见性

| 可见性 | 谁能看 |
|---|---|
| `public` | 所有人 |
| `team` | 同团队（`user_team` 表） |
| `private` | 仅上传者 |

表变更：`doc.visibility` + `doc.team_id`，另加 `user_team(user_id, team_id)`。

## 关键设计：过滤在打分阶段，不在结果裁剪

```java
// ChunkIndex.searchLocked
for (Entry e : snapshot) {
    if (allowedDocIds != null && !allowedDocIds.contains(e.docId())) {
        continue;            // 打分前就跳过
    }
    ...
}
```

如果先取 top-k 再裁剪，会有两个问题：

1. **结果被稀释**：top-5 里有 4 条无权访问，用户实际只看到 1 条
2. **更糟的是答案泄漏**：生成层可能基于他看不到的内容作答，引用却无法展开——用户看到"根据文档 X"，点开是 403

## 实测

| 步骤 | 结果 |
|---|---|
| doc 3 为 public，搜"学分" | 命中文档 `3,3,3,3,3` |
| 改成 `private` 且 `user_id=2` | — |
| 用户 1 再搜"学分" | **空结果**（不是少几条） |

空结果才是对的：用户 1 的所有可见文档里确实没有相关内容。

## 一个安全决策：不用请求头传 userId

最初想用 `X-User-Id` 请求头，**这是错的**——客户端可控，改个数字就能冒充别人读私有文档。

现有代码里已经有一句注释挡过一次：

```java
doc.setUserId(1L); // 当前单用户；不能将客户端传入的 userId 当作授权依据。
```

所以改成统一的 `CurrentUser`：

```java
@Component
public class CurrentUser {
    public static final long DEMO_USER = 1L;
    public long id() {
        // 接入认证后：return SecurityContextHolder...getPrincipal();
        return DEMO_USER;
    }
}
```

**接 SSO 时只改这一个类**，检索、上传、问答的调用方都不用动。

## 管理接口

```
PUT /api/doc/{id}/visibility
{"visibility": "team", "teamId": 10}
```

校验：不支持的值报错；`team` 必须带 `teamId`。

## 没做的（企业产品的完整权限远不止这些）

| 缺口 | 真实做法 |
|---|---|
| 认证 | SSO / OAuth / LDAP，`CurrentUser` 从会话取 |
| 文档 ACL 列表 | 逐文档授权给指定用户/组，不是三档 |
| 部门树继承 | 上级部门可见下级文档 |
| 检索审计 | 记录"谁查了什么、看到了哪些文档"，合规要求 |
| 缓存失效 | 权限变更后清掉该用户的检索缓存 |

三档可见性是**最小可用**，不是完整方案。写在这里，避免误以为权限做完了。

## 为什么这条比"再调一次检索算法"重要

检索算法调三轮，结论都是"小语料上差别不大"。

而权限做错是**事故**——不是效果差，是把不该给的内容给出去了。企业采购知识库产品时，权限模型是第一批要评审的东西。
