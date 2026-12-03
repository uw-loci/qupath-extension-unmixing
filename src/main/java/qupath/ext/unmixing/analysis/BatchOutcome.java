/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.analysis;

import java.util.List;

/**
 * What a run did to each of its images.
 *
 * @param status {@code complete} (every image), {@code partial}, {@code failed} or {@code canceled}
 * @param runId the run ID
 * @param runFolder {@code unmixing/runs/<runId>/}
 * @param images one outcome per image, in run order
 * @param message one line for people, e.g. "Unmixed 2 of 3 images (0 failed, 1 skipped)."
 */
public record BatchOutcome(String status, String runId, String runFolder, List<UnmixOutcome> images, String message) {

    /** @return outcomes with this status */
    public List<UnmixOutcome> withStatus(String s) {
        return images.stream().filter(o -> s.equals(o.status())).toList();
    }

    @Override
    public String toString() {
        StringBuilder sb =
                new StringBuilder(message).append(" Run ").append(runId).append('\n');
        for (UnmixOutcome o : images) {
            String tag =
                    switch (o.status()) {
                        case "complete" -> "[OK]  ";
                        case "skipped" -> "[SKIP]";
                        case "canceled" -> "[STOP]";
                        default -> "[FAIL]";
                    };
            sb.append(tag)
                    .append(' ')
                    .append(o.imageName())
                    .append(o.outputEntryName() == null ? "" : " -> " + o.outputEntryName())
                    .append(o.message() == null ? "" : ": " + o.message())
                    .append('\n');
        }
        return sb.toString().stripTrailing();
    }
}
