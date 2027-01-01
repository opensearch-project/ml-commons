/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;

/** Captures the lines one class logs at INFO or above while the capture is open. */
public final class TestLogCapture implements AutoCloseable {
    public final List<String> lines = Collections.synchronizedList(new ArrayList<>());
    private final LoggerContext context;
    private final LoggerConfig loggerConfig;
    private final Level originalLevel;
    private final AbstractAppender appender;

    private TestLogCapture(Class<?> loggerOwner) {
        context = (LoggerContext) LogManager.getContext(false);
        loggerConfig = context.getConfiguration().getLoggerConfig(loggerOwner.getName());
        originalLevel = loggerConfig.getLevel();
        appender = new AbstractAppender(
            "test-log-capture-" + loggerOwner.getSimpleName(),
            null,
            PatternLayout.createDefaultLayout(),
            false
        ) {
            @Override
            public void append(LogEvent event) {
                if (loggerOwner.getName().equals(event.getLoggerName())) {
                    lines.add(event.getMessage().getFormattedMessage());
                }
            }
        };
        appender.start();
        loggerConfig.setLevel(Level.INFO);
        loggerConfig.addAppender(appender, Level.INFO, null);
        context.updateLoggers();
    }

    public static TestLogCapture infoOf(Class<?> loggerOwner) {
        return new TestLogCapture(loggerOwner);
    }

    @Override
    public void close() {
        loggerConfig.removeAppender(appender.getName());
        appender.stop();
        loggerConfig.setLevel(originalLevel);
        context.updateLoggers();
    }
}
