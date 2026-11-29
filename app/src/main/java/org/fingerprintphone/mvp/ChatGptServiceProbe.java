package org.fingerprintphone.mvp;

import android.net.Network;
import android.os.SystemClock;

import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import javax.net.ssl.HttpsURLConnection;

/** Unauthenticated reachability checks through the current personal VPN. */
final class ChatGptServiceProbe {
    private static final List<URI> ENDPOINTS = List.of(
            URI.create("https://android.chat.openai.com/"),
            URI.create("https://auth.openai.com/"));
    private static final int TIMEOUT_MILLIS = 4_000;
    private static final long TOTAL_TIMEOUT_MILLIS = 12_000;
    private static final long ROUTE_CHECK_MILLIS = 150;
    private static final ThreadPoolExecutor PROBES = newExecutor("chatgpt-service-probe");
    private static final ThreadPoolExecutor DISCONNECTS = newExecutor("chatgpt-probe-disconnect");

    record Result(String host, int status, ProbeIssue issue, long elapsedMillis) {}

    private ChatGptServiceProbe() {}

    static List<Result> run(Network network, BooleanSupplier stillCurrent,
                            BooleanSupplier stillWaitingForCurrentRoute) throws VpnController.Failure {
        requireCurrent(stillWaitingForCurrentRoute);
        long deadline = SystemClock.elapsedRealtime() + TOTAL_TIMEOUT_MILLIS;
        var probe = new ActiveProbe();
        Future<List<Result>> pending;
        try {
            pending = PROBES.submit(() -> probe.run(network, stillCurrent));
        } catch (RejectedExecutionException busy) {
            throw new VpnController.Failure("上一轮服务检测仍在结束，请稍后再试。");
        }
        try {
            while (true) {
                requireCurrent(stillWaitingForCurrentRoute);
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new VpnController.Failure("ChatGPT 服务检测超时（12 秒），请重试。");
                try {
                    List<Result> results = pending.get(Math.min(remaining, ROUTE_CHECK_MILLIS), TimeUnit.MILLISECONDS);
                    requireCurrent(stillWaitingForCurrentRoute);
                    if (SystemClock.elapsedRealtime() >= deadline)
                        throw new VpnController.Failure("ChatGPT 服务检测超时（12 秒），请重试。");
                    return results;
                } catch (TimeoutException waiting) {
                    // Recheck the route and the whole-operation deadline, including name resolution.
                }
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new VpnController.Failure("已取消 ChatGPT 服务检测。");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof VpnController.Failure refusal) throw refusal;
            throw new VpnController.Failure("无法完成 ChatGPT 服务检测，请重试。");
        } finally {
            if (!pending.isDone()) probe.cancel(pending);
        }
    }

    private static ThreadPoolExecutor newExecutor(String name) {
        // Android's resolver can ignore interruption. Bound stranded tasks and refuse new work
        // while both slots are occupied instead of queuing requests for a stale VPN.
        return new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void requireCurrent(BooleanSupplier stillCurrent) throws VpnController.Failure {
        if (!stillCurrent.getAsBoolean())
            throw new VpnController.Failure("检测期间个人区线路已变化，请连接后重新检测 ChatGPT 服务。");
    }

    private static final class ActiveProbe {
        private final AtomicReference<HttpsURLConnection> connectionInUse = new AtomicReference<>();
        private volatile boolean cancelled;

        List<Result> run(Network network, BooleanSupplier stillCurrent) throws VpnController.Failure {
            var results = new ArrayList<Result>(ENDPOINTS.size());
            for (URI endpoint : ENDPOINTS) {
                requireRunning();
                requireCurrent(stillCurrent);
                results.add(check(network, endpoint));
            }
            requireCurrent(stillCurrent);
            return List.copyOf(results);
        }

        void cancel(Future<?> pending) {
            cancelled = true;
            pending.cancel(true);
            HttpsURLConnection connection = connectionInUse.get();
            if (connection != null) {
                try {
                    // Do not wait on Android networking locks when stopping or timing out.
                    DISCONNECTS.execute(connection::disconnect);
                } catch (RejectedExecutionException busy) {
                    // The probe worker still disconnects in its finally block.
                }
            }
        }

        private void requireRunning() throws VpnController.Failure {
            if (cancelled || Thread.currentThread().isInterrupted())
                throw new VpnController.Failure("已取消 ChatGPT 服务检测。");
        }

        private Result check(Network network, URI endpoint) throws VpnController.Failure {
            long started = SystemClock.elapsedRealtime();
            HttpsURLConnection connection = null;
            int status = 0;
            ProbeIssue issue = null;
            try {
                connection = (HttpsURLConnection) network.openConnection(endpoint.toURL(), Proxy.NO_PROXY);
                connectionInUse.set(connection);
                requireRunning();
                connection.setConnectTimeout(TIMEOUT_MILLIS);
                connection.setReadTimeout(TIMEOUT_MILLIS);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setRequestMethod("HEAD");
                connection.setRequestProperty("Connection", "close");
                requireRunning();
                status = connection.getResponseCode();
                if (status < 100 || status > 599) {
                    status = 0;
                    issue = ProbeIssue.HTTP_RESPONSE;
                }
            } catch (IOException unavailable) {
                issue = ProbeIssue.classify(unavailable);
            } finally {
                if (connection != null) {
                    try {
                        connection.disconnect();
                    } finally {
                        connectionInUse.compareAndSet(connection, null);
                    }
                }
            }
            return new Result(endpoint.getHost(), status, issue, SystemClock.elapsedRealtime() - started);
        }
    }
}
