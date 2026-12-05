package com.example.notify.it;

import com.example.notify.support.AbstractIntegrationTest;
import com.example.notify.support.ApiClient.TenantHandle;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;

import static com.example.notify.support.ApiClient.obj;
import static org.assertj.core.api.Assertions.assertThat;

public class RateLimitRaceIt extends AbstractIntegrationTest {

    @Test
    void concurrentPollerNeverDispatchMoreThanTheBurst() throws Exception {
        poller.pause();
        int[] sent = new int[20];
        for(int run = 0; run < sent.length; run++) {
            TenantHandle t = tenantWithQueue(5,60);
            race(8, () -> poller.pollOnce());
            sent[run] = jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = ? AND status <> 'QUEUED'", Integer.class, t.id());
        }
        System.out.println("sent per run (cap 5): " + Arrays.toString(sent));
        assertThat(Arrays.stream(sent).max().getAsInt()).isLessThanOrEqualTo(5);
    }

    @Test
    void timeToDrainUnthrottledTenants() throws Exception {
        poller.pause();
        StringJoiner ids = new StringJoiner("', '", "'", "'");
        for (int i = 0; i < 20; i++) {
            ids.add(tenantWithQueue(1000, 40).id().toString());
            String queued = "SELECT COUNT(*) FROM notifications WHERE status = 'QUEUED' AND tenant_id IN (" + ids + ")";
            long start = System.nanoTime();
            race(6, () -> {while (jdbc.queryForObject(queued, Integer.class) > 0) {poller.pollOnce(); Thread.sleep(10);} return 0;});
            System.out.println("drained 800 in " + (System.nanoTime() - start/ 1_000_000 + " ms"));
        }
    }

    private TenantHandle tenantWithQueue(int cap, int count) {
        TenantHandle t = api.newTenant(cap, cap);
        ObjectNode batch = obj();
        for(int i = 0; i < count; i++) {
            batch.withArray("notifications").add(api.sendBody("SMS", "+9100000000" + i, null, "otp " + i));
        }
        api.post("/api/v1/notifications/batch", t.apiKey(), batch);
        return t;
    }

    private void race(int threads, Callable<Integer> body) throws  Exception {
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Integer>> runs = new ArrayList<>();
        for(int i =0; i < threads; i++) {
            runs.add(pool.submit(() -> {start.await(); return body.call();}));
        }
        for(Future<Integer> r: runs) r.get(120, TimeUnit.SECONDS);
        pool.shutdown();
    }
}
