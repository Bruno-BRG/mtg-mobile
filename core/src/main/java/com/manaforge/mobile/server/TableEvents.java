package com.manaforge.mobile.server;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * GET /api/tables/stream on the phone: a `table` event with the table's code whenever a table changes, so the lobby
 * and the ready room reload, as with the server's stream. Events carry no table data.
 */
final class TableEvents {

    private static final long KEEPALIVE_SECONDS = 15;

    private final List<BlockingQueue<String>> listeners = new CopyOnWriteArrayList<>();

    void changed(String code) {
        for (BlockingQueue<String> listener : listeners) {
            listener.offer(code);
        }
    }

    Reply stream() {
        return EventStream.open("table-stream", out -> {
            BlockingQueue<String> queue = new LinkedBlockingQueue<>();
            listeners.add(queue);
            try {
                while (true) {
                    String code = queue.poll(KEEPALIVE_SECONDS, TimeUnit.SECONDS);
                    if (code == null) {
                        out.comment("keepalive");
                    } else {
                        out.event("table", Json.write(java.util.Map.of("code", code)));
                    }
                }
            } finally {
                listeners.remove(queue);
            }
        });
    }
}
