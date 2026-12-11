package com.manaforge.mobile.server;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * A text/event-stream body fed by a thread of its own. The HTTP server reads the pipe and sends what arrives at once
 * (chunked, never gzipped). When the client goes away the next write fails and the feeding thread stops.
 */
final class EventStream {

    interface Feeder {
        /** Writes events until the stream should end. Returning or throwing ends the response. */
        void feed(EventStream out) throws IOException, InterruptedException;
    }

    private final PipedOutputStream sink;
    private final PipedInputStream source;

    private EventStream() throws IOException {
        source = new PipedInputStream(1 << 16);
        sink = new PipedOutputStream(source);
    }

    static Reply open(String name, Feeder feeder) {
        try {
            EventStream stream = new EventStream();
            Thread thread = new Thread(() -> {
                try {
                    stream.comment("connected");
                    feeder.feed(stream);
                } catch (InterruptedIOException | InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (IOException | RuntimeException ignored) {
                    // The client left, or the source failed; either way the stream ends here.
                } finally {
                    stream.close();
                }
            }, name);
            thread.setDaemon(true);
            thread.start();
            return Reply.stream(200, "text/event-stream", stream.source)
                    .header("Cache-Control", "no-cache")
                    .header("X-Accel-Buffering", "no");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    void event(String name, String data) throws IOException {
        write("event: " + name + "\ndata: " + data.replace("\n", "\ndata: ") + "\n\n");
    }

    void comment(String text) throws IOException {
        write(": " + text + "\n\n");
    }

    private synchronized void write(String text) throws IOException {
        sink.write(text.getBytes(StandardCharsets.UTF_8));
        sink.flush();
    }

    private void close() {
        try {
            sink.close();
        } catch (IOException ignored) {
            // Already closed by the reader.
        }
    }
}
