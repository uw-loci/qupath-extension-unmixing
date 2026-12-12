/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.ui;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The console window opens however the instance was first fetched. */
class PythonConsoleWindowTest {

    @BeforeAll
    static void startFx() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        try {
            Platform.startup(started::countDown);
        } catch (IllegalStateException alreadyRunning) {
            started.countDown();
        } catch (UnsupportedOperationException noDisplay) {
            Assumptions.abort("no display for JavaFX");
        }
        assertTrue(started.await(10, TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
    }

    @Test
    void theWindowOpensWhenTheInstanceWasFirstFetchedOffTheFxThread() throws InterruptedException {
        PythonConsoleWindow console = PythonConsoleWindow.getInstance();
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean showing = new AtomicBoolean();
        Platform.runLater(() -> {
            console.show();
            showing.set(Window.getWindows().stream()
                    .anyMatch(w -> w instanceof Stage s
                            && s.isShowing()
                            && "Spectral Unmixing Python Console".equals(s.getTitle())));
            Window.getWindows().stream()
                    .filter(w -> w instanceof Stage)
                    .toList()
                    .forEach(Window::hide);
            done.countDown();
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertTrue(showing.get());
    }
}
