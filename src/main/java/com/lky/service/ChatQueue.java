package com.lky.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 问话排队：同一个会话（私聊或某个群）里的问题按先来后到一个一个答，
 * 不会两个人同时问就把回复搅在一起；不同会话可以并行，各有各的队。
 */
@Service
public class ChatQueue {

    private static final Logger log = LoggerFactory.getLogger(ChatQueue.class);

    private final Map<String, Deque<Runnable>> queues = new ConcurrentHashMap<>();
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool;

    public ChatQueue(@Value("${chat.workers:2}") int workers) {
        this.pool = Executors.newFixedThreadPool(Math.max(1, workers));
    }

    /**
     * 把一个问答任务排进队列。
     *
     * @return 前面还排着几个，0 表示马上开始
     */
    public int submit(String session, Runnable task) {
        Deque<Runnable> queue = queues.computeIfAbsent(session, key -> new ArrayDeque<>());
        int ahead;
        synchronized (queue) {
            queue.add(task);
            ahead = queue.size() - 1;
        }
        ensureWorker(session);
        return ahead;
    }

    /** 每个会话只留一个干活的人，队里有人就接着干。 */
    private void ensureWorker(String session) {
        if (!busy.add(session)) {
            return;
        }
        pool.submit(() -> {
            Deque<Runnable> queue = queues.get(session);
            try {
                while (true) {
                    Runnable task;
                    synchronized (queue) {
                        task = queue.poll();
                    }
                    if (task == null) {
                        break;
                    }
                    try {
                        task.run();
                    } catch (RuntimeException e) {
                        log.warn("排队任务出错：{}", e.toString());
                    }
                }
            } finally {
                busy.remove(session);
                // 收尾这一下可能刚好有人塞了新任务进来，补一次
                boolean more;
                synchronized (queue) {
                    more = !queue.isEmpty();
                }
                if (more) {
                    ensureWorker(session);
                }
            }
        });
    }

    /** 当前排着的总数，方便看状态。 */
    public int depth() {
        AtomicInteger total = new AtomicInteger();
        queues.values().forEach(queue -> {
            synchronized (queue) {
                total.addAndGet(queue.size());
            }
        });
        return total.get();
    }
}
