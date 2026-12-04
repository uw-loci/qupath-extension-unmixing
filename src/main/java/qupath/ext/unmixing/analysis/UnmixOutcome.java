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
 * What one unmixing run did.
 *
 * @param status {@code complete}, {@code canceled}, {@code failed} or {@code skipped}
 * @param runId the run ID; its folder is {@code unmixing/runs/<runId>/}
 * @param imageName the source image
 * @param outputEntryName the new or refreshed entry's name, or null
 * @param outputEntryId its ID, or null
 * @param outputFile the written OME-TIFF, or null
 * @param outputChannels the written image's channel names, in order; empty when no image was written
 * @param runFolder the run folder
 * @param message one line for people
 * @param warnings data-check warnings, as shown to users
 * @param tiles tiles computed
 * @param seconds run time
 */
public record UnmixOutcome(
        String status,
        String runId,
        String imageName,
        String outputEntryName,
        String outputEntryId,
        String outputFile,
        List<String> outputChannels,
        String runFolder,
        String message,
        List<String> warnings,
        long tiles,
        double seconds) {

    /** @return true when the run finished and wrote its output */
    public boolean isComplete() {
        return "complete".equals(status);
    }

    @Override
    public String toString() {
        return "Unmixing " + status + " (" + runId + "): " + message;
    }
}
