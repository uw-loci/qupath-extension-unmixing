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

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;
import qupath.ext.unmixing.check.ImageFacts;
import qupath.lib.images.servers.ImageServer;

/** The {@code provenance.image} map of a reference set (02c section 9). */
final class ImageProvenance {

    private ImageProvenance() {}

    static Map<String, Object> of(ImageFacts facts, ImageServer<BufferedImage> server, int z, int t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", facts.name());
        m.put("entry_id", facts.entryId());
        m.put(
                "uri",
                server.getURIs().isEmpty()
                        ? null
                        : server.getURIs().iterator().next().toString());
        m.put("channel_names", facts.channelNames());
        m.put("pixel_type", facts.pixelType());
        m.put("pixel_size_um", facts.pixelSizeUm());
        m.put("z", z);
        m.put("t", t);
        return m;
    }
}
