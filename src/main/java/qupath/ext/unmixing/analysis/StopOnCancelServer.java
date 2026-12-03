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

import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferFloat;
import java.awt.image.Raster;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TransformingImageServer;
import qupath.lib.regions.RegionRequest;

/**
 * The pass-1 file as the pyramid writer reads it: once the run is canceled, every region reads
 * as zeros at once, so the writer finishes in seconds and the partial file is then deleted.
 * Interrupting the writer instead makes it close its file while its worker threads still write
 * tiles, which logs a "Stream Closed" error per tile in flight.
 */
final class StopOnCancelServer extends TransformingImageServer<BufferedImage> {

    private final BooleanSupplier canceled;

    /**
     * @param level0 the pass-1 file, float32
     * @param canceled true once the run is canceled
     */
    StopOnCancelServer(ImageServer<BufferedImage> level0, BooleanSupplier canceled) {
        super(level0);
        this.canceled = canceled;
    }

    @Override
    public BufferedImage readRegion(RegionRequest request) throws IOException {
        if (!canceled.getAsBoolean()) {
            return super.readRegion(request);
        }
        int w = Math.max(1, (int) Math.round(request.getWidth() / request.getDownsample()));
        int h = Math.max(1, (int) Math.round(request.getHeight() / request.getDownsample()));
        int bands = nChannels();
        return new BufferedImage(
                ColorModelFactory.createColorModel(
                        PixelType.FLOAT32, getMetadata().getChannels()),
                Raster.createWritableRaster(
                        new BandedSampleModel(DataBuffer.TYPE_FLOAT, w, h, bands),
                        new DataBufferFloat(new float[bands][w * h], w * h),
                        null),
                false,
                null);
    }

    @Override
    protected ServerBuilder<BufferedImage> createServerBuilder() {
        return null;
    }

    @Override
    protected String createID() {
        return "stop-on-cancel:" + getWrappedServer().getPath();
    }

    @Override
    public String getServerType() {
        return getWrappedServer().getServerType();
    }
}
