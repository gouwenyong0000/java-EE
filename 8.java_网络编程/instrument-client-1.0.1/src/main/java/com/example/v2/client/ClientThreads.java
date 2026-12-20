package com.example.v2.client;

import java.util.concurrent.*;

/**
 * 客户端内部线程的创建工具。
 *
 * <p>请求、连接通知、数据通知等组件分别持有自己的执行器，独立排队并负责关闭。
 * 线程名用于定位阻塞位置。守护线程不会阻止 JVM 退出，客户端仍需显式关闭以释放资源。</p>
 */
final class ClientThreads {
    private ClientThreads() {}

    /**
     * 创建尚未启动的守护线程，便于调用方先保存线程引用再启动。
     *
     * @param name 在线程转储中显示的名称
     * @param task 线程运行时执行的任务
     * @return 由调用方或线程池启动的线程
     */
    static Thread daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    /**
     * 创建一个工作线程和一个有界的先进先出任务队列。
     *
     * @param name 工作线程名称
     * @param capacity 最多允许排队的任务数，不包含正在执行的任务
     * @param rejected 队列已满或执行器关闭时的处理策略，由使用方决定如何报告拒绝
     * @return 由调用组件负责关闭的单线程执行器
     */
    static ThreadPoolExecutor serial(String name, int capacity, RejectedExecutionHandler rejected) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity), task -> daemon(name, task), rejected);
    }
}
