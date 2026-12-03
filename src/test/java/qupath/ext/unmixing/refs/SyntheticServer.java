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

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;

/** uint16 test image whose value at (x, y, c) is {@code value.at(x, y, c)}; counts pixels read. */
final class SyntheticServer extends AbstractTileableImageServer {

    interface Value {
        int at(int x, int y, int c);
    }

    private final ImageServerMetadata metadata;
    private final Value value;
    long pixelsRead;

    SyntheticServer(int w, int h, List<String> channelNames, Value value) {
        this.value = value;
        List<ImageChannel> channels = new ArrayList<>();
        for (int c = 0; c < channelNames.size(); c++) {
            channels.add(ImageChannel.getInstance(channelNames.get(c), ImageChannel.getDefaultChannelColor(c)));
        }
        metadata = new ImageServerMetadata.Builder(SyntheticServer.class, "synthetic", w, h)
                .pixelType(PixelType.UINT16)
                .channels(channels)
                .rgb(false)
                .pixelSizeMicrons(0.5, 0.5)
                .preferredTileSize(256, 256)
                .levelsFromDownsamples(1.0)
                .name("synthetic.ome.tif")
                .build();
    }

    @Override
    protected synchronized BufferedImage readTile(TileRequest t) {
        int w = t.getTileWidth();
        int h = t.getTileHeight();
        int c = nChannels();
        pixelsRead += (long) w * h;
        short[][] banks = new short[c][w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                for (int ch = 0; ch < c; ch++) {
                    banks[ch][y * w + x] = (short) value.at(t.getImageX() + x, t.getImageY() + y, ch);
                }
            }
        }
        WritableRaster raster = Raster.createWritableRaster(
                new BandedSampleModel(DataBuffer.TYPE_USHORT, w, h, c), new DataBufferUShort(banks, w * h), null);
        return new BufferedImage(
                ColorModelFactory.createColorModel(PixelType.UINT16, metadata.getChannels()), raster, false, null);
    }

    @Override
    protected ServerBuilder<BufferedImage> createServerBuilder() {
        return null;
    }

    @Override
    protected String createID() {
        return "synthetic-" + System.identityHashCode(this);
    }

    @Override
    public Collection<URI> getURIs() {
        return List.of();
    }

    @Override
    public String getServerType() {
        return "test";
    }

    @Override
    public ImageServerMetadata getOriginalMetadata() {
        return metadata;
    }
}
