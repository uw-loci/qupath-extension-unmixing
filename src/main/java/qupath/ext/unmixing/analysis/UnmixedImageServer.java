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

import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferFloat;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.common.ColorTools;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;

/**
 * Abundance channels (plus a residual channel) computed tile by tile from a spectral image.
 * Full resolution only; every {@link #readTile} reads the source tile and unmixes it once.
 * Tiles are not kept in QuPath's tile cache, so a tile read twice is computed twice and shows up
 * in {@link #tilesComputed()}.
 *
 * <p>With a region, the server covers the region's bounding box and source pixels outside the
 * region's shape are set to 0 (which unmixes to 0 without a fit); a tile entirely outside it is
 * never sent to Python.
 */
public final class UnmixedImageServer extends AbstractTileableImageServer {

    private final ImageServer<BufferedImage> source;
    private final TileUnmixer unmixer;
    private final int components;
    private final boolean residualBand;
    private final ImageRegion bounds;
    private final Shape region;
    private final int sourceZ;
    private final int sourceT;
    private final boolean singlePlane;
    private final BooleanSupplier canceled;
    private final String id;
    private final ImageServerMetadata metadata;
    private final ColorModel colorModel;

    private final AtomicLong tilesComputed = new AtomicLong();
    private final AtomicLong tilesSkipped = new AtomicLong();
    private final AtomicLong tilesFailed = new AtomicLong();
    private TileUnmixer.TileStats stats = TileUnmixer.TileStats.EMPTY; // guarded by this
    private volatile String firstFailure;
    private final java.util.concurrent.ConcurrentSkipListMap<String, byte[]> tileHashes =
            new java.util.concurrent.ConcurrentSkipListMap<>();
    private final java.util.concurrent.ConcurrentSkipListMap<String, byte[]> inputHashes =
            new java.util.concurrent.ConcurrentSkipListMap<>();
    private final SaturationCount saturation;

    /**
     * The output's channels: one per component, then {@code Residual}. A component named like a
     * source channel (ignoring case) takes that channel's color; the others take QuPath's default
     * colors.
     *
     * @param names component names, in output order
     * @param residualBand add a {@code Residual} channel
     * @param sourceChannels the source image's channels
     * @return the channels with their display colors
     */
    /** Display color of the {@code Residual} channel: gray, so it reads as no dye. */
    static final int RESIDUAL_COLOR = ColorTools.packRGB(160, 160, 160);

    static List<ImageChannel> outputChannels(
            List<String> names, boolean residualBand, List<ImageChannel> sourceChannels) {
        List<ImageChannel> channels = new ArrayList<>();
        for (String n : names) {
            Integer color = null;
            for (ImageChannel c : sourceChannels) {
                if (c.getName() != null && c.getName().strip().equalsIgnoreCase(n.strip())) {
                    color = c.getColor();
                    break;
                }
            }
            channels.add(ImageChannel.getInstance(
                    n, color != null ? color : ImageChannel.getDefaultChannelColor(channels.size())));
        }
        if (residualBand) {
            channels.add(ImageChannel.getInstance("Residual", RESIDUAL_COLOR));
        }
        return channels;
    }

    /**
     * @param source the spectral image
     * @param names component names; output channels in this order
     * @param residualBand add a {@code Residual} channel
     * @param unmixer solves each tile
     * @param bounds part of the source to cover (level 0); its z and t are used when {@code singlePlane}
     * @param region pixels to keep inside {@code bounds}, in source coordinates, or null for all
     * @param singlePlane cover only the plane of {@code bounds}, else every z and t of the source
     * @param canceled checked before each tile; true makes the tile fail
     * @param runId makes the server ID unique
     */
    public UnmixedImageServer(
            ImageServer<BufferedImage> source,
            List<String> names,
            boolean residualBand,
            TileUnmixer unmixer,
            ImageRegion bounds,
            Shape region,
            boolean singlePlane,
            BooleanSupplier canceled,
            String runId) {
        this.source = source;
        this.unmixer = unmixer;
        this.components = names.size();
        this.residualBand = residualBand;
        this.bounds = bounds;
        this.region = region;
        this.sourceZ = bounds.getZ();
        this.sourceT = bounds.getT();
        this.singlePlane = singlePlane;
        this.canceled = canceled == null ? () -> false : canceled;
        this.id = "qupath-unmixing:" + source.getPath() + "#" + runId;
        List<ImageChannel> channels =
                outputChannels(names, residualBand, source.getMetadata().getChannels());
        var cal = source.getPixelCalibration();
        var builder = new ImageServerMetadata.Builder(source.getMetadata())
                .width(bounds.getWidth())
                .height(bounds.getHeight())
                .pixelType(PixelType.FLOAT32)
                .rgb(false)
                .channels(channels)
                .preferredTileSize(UnmixingSettings.TILE_SIZE, UnmixingSettings.TILE_SIZE)
                .levelsFromDownsamples(1.0)
                .name(source.getMetadata().getName() + " (unmixed)");
        if (singlePlane) {
            builder.sizeZ(1).sizeT(1);
        }
        if (cal.hasPixelSizeMicrons()) {
            builder.pixelSizeMicrons(cal.getPixelWidthMicrons(), cal.getPixelHeightMicrons());
        }
        this.metadata = builder.build();
        this.colorModel = ColorModelFactory.createColorModel(PixelType.FLOAT32, channels);
        this.saturation = SaturationCount.forServer(source);
    }

    @Override
    protected BufferedImage readTile(TileRequest request) throws IOException {
        if (canceled.getAsBoolean()) {
            throw new IOException("Canceled");
        }
        tilesComputed.incrementAndGet();
        try {
            return computeTile(request);
        } catch (IOException | RuntimeException e) {
            if (tilesFailed.incrementAndGet() == 1) {
                firstFailure = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            throw e;
        }
    }

    private BufferedImage computeTile(TileRequest request) throws IOException {
        int w = request.getTileWidth();
        int h = request.getTileHeight();
        int sx = bounds.getX() + request.getImageX();
        int sy = bounds.getY() + request.getImageY();
        int z = singlePlane ? sourceZ : request.getZ();
        int t = singlePlane ? sourceT : request.getT();
        byte[] mask = regionMask(sx, sy, w, h);
        int bandsOut = components + (residualBand ? 1 : 0);
        if (mask != null && allZero(mask)) {
            tilesSkipped.incrementAndGet();
            float[][] zeros = new float[bandsOut][w * h];
            inputHashes.put(tileKey(request), new byte[0]);
            saturation.put(tileKey(request), 0, new long[source.nChannels()], null);
            remember(request, zeros);
            return image(zeros, w, h);
        }
        RegionRequest rr = RegionRequest.createInstance(source.getPath(), 1.0, sx, sy, w, h, z, t);
        BufferedImage img = RegionReads.readRegionPadded(source, rr);
        int c = source.nChannels();
        float[] chw = new float[c * w * h];
        Raster raster = img.getRaster();
        long[] saturated = new long[c];
        boolean[] anySaturated = saturation.measurable() ? new boolean[w * h] : null;
        for (int b = 0; b < c; b++) {
            float[] band = raster.getSamples(0, 0, w, h, b, (float[]) null);
            // Raw values, before the region mask or anything else changes them.
            saturated[b] = saturation.countBand(band, mask, anySaturated);
            if (mask != null) {
                for (int i = 0; i < band.length; i++) {
                    if (mask[i] == 0) {
                        band[i] = 0f;
                    }
                }
            }
            System.arraycopy(band, 0, chw, b * w * h, w * h);
        }
        saturation.put(
                tileKey(request), mask == null ? (long) w * h : SaturationCount.ones(mask), saturated, anySaturated);
        rememberInput(request, chw);
        TileUnmixer.Result result = unmixer.unmix(chw, c, h, w);
        if (result.bands().length != components + 1) {
            throw new IOException("Unmixing returned " + result.bands().length + " bands for " + components
                    + " components plus the residual");
        }
        synchronized (this) {
            stats = stats.plus(result.stats());
        }
        float[][] bands = new float[bandsOut][];
        System.arraycopy(result.bands(), 0, bands, 0, bandsOut);
        remember(request, bands);
        return image(bands, w, h);
    }

    /** Hashes a tile's output values (float32, little endian, band by band). */
    private void remember(TileRequest request, float[][] bands) {
        java.security.MessageDigest md = sha256();
        java.nio.ByteBuffer buf =
                java.nio.ByteBuffer.allocate(bands[0].length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float[] band : bands) {
            buf.clear();
            buf.asFloatBuffer().put(band);
            md.update(buf.array(), 0, band.length * 4);
        }
        tileHashes.put(tileKey(request), md.digest());
    }

    /** Hashes a tile's solver input: the source values inside the region, float32 little endian. */
    private void rememberInput(TileRequest request, float[] chw) {
        java.security.MessageDigest md = sha256();
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(chw.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.asFloatBuffer().put(chw);
        md.update(buf.array());
        inputHashes.put(tileKey(request), md.digest());
    }

    private static String tileKey(TileRequest request) {
        return String.format(
                java.util.Locale.ROOT,
                "%05d,%05d,%010d,%010d",
                request.getT(),
                request.getZ(),
                request.getImageY(),
                request.getImageX());
    }

    /**
     * @return SHA-256 over the tiles' input hashes in (t, z, y, x) order: the source values that
     *     were unmixed (pixels outside the region count as 0, tiles outside it as empty), whatever
     *     order the tiles were read in
     */
    public String inputHash() {
        return combine(inputHashes);
    }

    /**
     * @return SHA-256 over the tiles' hashes in (t, z, y, x) order: equal for equal output
     *     values, whatever order the tiles were computed in
     */
    public String pixelHash() {
        return combine(tileHashes);
    }

    private static String combine(java.util.SortedMap<String, byte[]> hashes) {
        java.security.MessageDigest md = sha256();
        hashes.forEach((k, v) -> {
            md.update(k.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            md.update(v);
        });
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    private static java.security.MessageDigest sha256() {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private BufferedImage image(float[][] bands, int w, int h) {
        WritableRaster raster = Raster.createWritableRaster(
                new BandedSampleModel(DataBuffer.TYPE_FLOAT, w, h, bands.length),
                new DataBufferFloat(bands, w * h),
                null);
        return new BufferedImage(colorModel, raster, false, null);
    }

    /** @return 1 = keep, 0 = outside the region, per pixel of the tile; null when there is no region */
    private byte[] regionMask(int x, int y, int w, int h) {
        if (region == null) {
            return null;
        }
        if (!region.intersects(x, y, w, h)) {
            return new byte[w * h];
        }
        BufferedImage m = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = m.createGraphics();
        try {
            g.translate(-x, -y);
            g.setColor(java.awt.Color.WHITE);
            g.fill(region);
        } finally {
            g.dispose();
        }
        byte[] px = (byte[]) m.getRaster().getDataElements(0, 0, w, h, null);
        return px;
    }

    private static boolean allZero(byte[] mask) {
        for (byte b : mask) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    /** @return {@link #readTile} calls so far, including failed and skipped tiles */
    public long tilesComputed() {
        return tilesComputed.get();
    }

    /** @return tiles outside the region, written as 0 without Python */
    public long tilesSkipped() {
        return tilesSkipped.get();
    }

    /** @return tiles that failed (the writer logs and skips them, so the caller must check) */
    public long tilesFailed() {
        return tilesFailed.get();
    }

    /** @return the first tile failure's message, or null */
    public String firstFailure() {
        return firstFailure;
    }

    /** @return the saturated-pixel counts over every tile computed so far (raw source values) */
    public SaturationCount saturation() {
        return saturation;
    }

    /** @return {@link #saturation()} as a report, with the source's channel names and pixel size */
    public SaturationCount.Report saturationReport() {
        List<String> names = new ArrayList<>();
        for (ImageChannel ch : source.getMetadata().getChannels()) {
            names.add(ch.getName());
        }
        return saturation.report(names, source.getPixelCalibration(), metadata.getSizeZ() * metadata.getSizeT());
    }

    /** @return the counts summed over every tile so far */
    public synchronized TileUnmixer.TileStats stats() {
        return stats;
    }

    /** @return level-0 tiles over every plane this server covers */
    public long tileCount() {
        long across = (metadata.getWidth() + UnmixingSettings.TILE_SIZE - 1) / UnmixingSettings.TILE_SIZE;
        long down = (metadata.getHeight() + UnmixingSettings.TILE_SIZE - 1) / UnmixingSettings.TILE_SIZE;
        return across * down * metadata.getSizeZ() * metadata.getSizeT();
    }

    /** Computed tiles are not cached: each is read once by the writer, and a repeat must be visible. */
    @Override
    protected Map<RegionRequest, BufferedImage> getCache() {
        return null;
    }

    @Override
    protected ServerBuilder<BufferedImage> createServerBuilder() {
        return null;
    }

    @Override
    protected String createID() {
        return id;
    }

    @Override
    public Collection<URI> getURIs() {
        return source.getURIs();
    }

    @Override
    public String getServerType() {
        return "Spectral unmixing (LUMIC)";
    }

    @Override
    public ImageServerMetadata getOriginalMetadata() {
        return metadata;
    }
}
