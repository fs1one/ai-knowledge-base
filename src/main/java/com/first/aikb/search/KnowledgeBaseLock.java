package com.first.aikb.search;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * 单实例中的资料发布边界。替换/删除/重建持写锁直到事务提交与索引失效完成；
 * 检索持读锁，防止重建把旧快照发布回内存，或一次混合检索混用两个版本。
 */
@Component
public class KnowledgeBaseLock {
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    public <T> T read(Supplier<T> action) {
        lock.readLock().lock();
        try {
            return action.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    public <T> T write(Supplier<T> action) {
        lock.writeLock().lock();
        try {
            return action.get();
        } finally {
            lock.writeLock().unlock();
        }
    }
}
