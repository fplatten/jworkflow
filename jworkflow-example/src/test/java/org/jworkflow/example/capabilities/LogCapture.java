package org.jworkflow.example.capabilities;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Captures what an example's {@code main} logs, so tests can check that it runs and reports. */
final class LogCapture {
    private LogCapture() {
    }

    static List<String> messagesOf(Class<?> example, ThrowingRunnable main) throws Exception {
        Logger logger = Logger.getLogger(example.getName());
        List<String> messages = new ArrayList<>();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord logRecord) { messages.add(logRecord.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(capture);
        try {
            main.run();
        } finally {
            logger.removeHandler(capture);
        }
        return messages;
    }

    static boolean anyContains(List<String> messages, String text) {
        return messages.stream().anyMatch(message -> message.contains(text));
    }

    static Supplier<String> describe(List<String> messages) {
        return messages::toString;
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
