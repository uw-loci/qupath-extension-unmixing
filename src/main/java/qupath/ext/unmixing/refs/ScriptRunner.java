/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.refs;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.Map;
import java.util.function.BiConsumer;
import org.apposed.appose.Service.ResponseType;
import org.apposed.appose.Service.Task;
import qupath.ext.unmixing.service.ApposeUnmixingService;

/** Runs one reference-builder task script and returns its {@code result_json}. */
@FunctionalInterface
public interface ScriptRunner {

    /**
     * @param script script name without {@code .py}
     * @param inputs task inputs
     * @param progress receives (current, maximum) from the script's updates; may be null
     * @return the parsed result
     * @throws IOException if the task failed or reported an error
     */
    JsonObject run(String script, Map<String, Object> inputs, BiConsumer<Long, Long> progress) throws IOException;

    /** The Python processes; the environment is set up first if needed. */
    static ScriptRunner python(ApposeUnmixingService service) {
        return (script, inputs, progress) -> {
            if (!service.isAvailable()) {
                service.initialize(null);
            }
            Task task = service.runTask(script, inputs, event -> {
                if (progress != null && event.responseType == ResponseType.UPDATE && event.maximum > 0) {
                    progress.accept(event.current, event.maximum);
                }
            });
            return parse(script, task.outputs.get("result_json"));
        };
    }

    /** Parses a script's {@code result_json}; an {@code error} member becomes an IOException. */
    static JsonObject parse(String script, Object resultJson) throws IOException {
        if (resultJson == null) {
            throw new IOException(script + " returned no result");
        }
        JsonElement e = JsonParser.parseString(String.valueOf(resultJson));
        if (!e.isJsonObject()) {
            throw new IOException(script + " returned an unexpected result");
        }
        JsonObject o = e.getAsJsonObject();
        if (o.has("error")) {
            throw new IOException(o.get("error").getAsString());
        }
        return o;
    }
}
