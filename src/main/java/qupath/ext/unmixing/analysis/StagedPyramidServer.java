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
import java.awt.image.ColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferFloat;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.lib.awt.common.BufferedImageTools;
import qupath.lib.color.ColorModelFactory;
import qupath.lib.images.servers.AbstractTileableImageServer;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServerBuilder.ServerBuilder;
import qupath.lib.images.servers.ImageServerMetadata;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.PixelType;
import qupath.lib.images.servers.ServerTools;
import qupath.lib.images.servers.TileRequest;
import qupath.lib.images.servers.TileRequestManager;
import qupath.lib.regions.RegionRequest;

/**
 * A pyramid over a single-level float32 server, built while the pyramid writer reads it, so the
 * level-0 source is computed once and never stored whole.
 *
 * <p>Every lower level is computed exactly as QuPath's {@code PyramidGeneratingImageServer}
 * computes it (a level k tile is {@code BufferedImageTools.resize} of the level k-1 region it
 * covers), only earlier: as soon as the level k-1 tiles of a level k tile have been read, that tile
 * is computed and written to a raw staging file ({@code level<k>.raw} in the staging folder, one
 * fixed slot per tile), and the level k-1 tiles are dropped. When the writer reaches level k it
 * reads the staged tiles back. A staging file is deleted once every tile in it has been read.
 *
 * <p>This relies on the writer asking for each level's tiles in this server's order, one level
 * after another, which QuPath 0.7's {@code OMEPyramidWriter} does when given these downsamples. A
 * tile that was not staged is computed through QuPath's own pyramid instead (same values, slower)
 * and counted in {@link #fallbacks()}. Once {@code canceled} is true every read returns zeros, so
 * the writer runs out quickly without being interrupted.
 */
public final class StagedPyramidServer extends AbstractTileableImageServer {

    private static final Logger logger = LoggerFactory.getLogger(StagedPyramidServer.class);

    private final ImageServer<BufferedImage> base;
    private final ImageServerMetadata metadata;
    private final ColorModel colorModel;
    private final Path stagingDir;
    private final BooleanSupplier canceled;
    private final int bands;
    private final double[] downsamples;

    /** Index of each tile within its level, by region. Filled in the constructor, read-only after. */
    private final Map<RegionRequest, Integer> slotOf = new HashMap<>();
    /** The level k tile each level k-1 tile belongs to. */
    private final Map<RegionRequest, TileRequest> parentOf = new HashMap<>();
    /** The level k-1 tiles of each level k tile. */
    private final Map<RegionRequest, List<RegionRequest>> childrenOf = new HashMap<>();
    /** Level k-1 tiles not yet read, per level k tile. */
    private final Map<RegionRequest, AtomicInteger> missing = new HashMap<>();

    /** Level k-1 tiles waiting for the rest of their group. */
    private final Map<RegionRequest, BufferedImage> pending = new ConcurrentHashMap<>();

    private final FileChannel[] channels;
    private final long[] slotBytes;
    /** Per level: 1 for each tile already handed to the next level's group. */
    private final AtomicIntegerArray[] offered;
    /** Per level: 1 for each tile written to the staging file. */
    private final AtomicIntegerArray[] staged;
    /** Per level: 1 for each tile the writer has read. */
    private final AtomicIntegerArray[] served;

    private final AtomicInteger[] servedCount;
    private final int[] tilesPerLevel;
    private final Set<Integer> deletedLevels = ConcurrentHashMap.newKeySet();

    private final AtomicLong pendingBytes = new AtomicLong();
    private final AtomicLong peakPendingBytes = new AtomicLong();
    private final AtomicLong stagedBytes = new AtomicLong();
    private final AtomicLong peakStagedBytes = new AtomicLong();
    private final AtomicLong fallbacks = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicInteger levelReached = new AtomicInteger();
    private volatile String firstFailure;
    private volatile ImageServer<BufferedImage> fallbackServer;
    private volatile boolean closed;

    private TileRequestManager bandedFor;
    private TileRequestManager banded;

    /**
     * @param base single-level float32 source (level 0)
     * @param tileSize output tile size
     * @param downsamples the downsamples the writer is given, ascending, the first 1
     * @param stagingDir folder for the staged levels; created, and emptied by {@link #close()}
     * @param canceled true once the run is canceled; reads then return zeros
     * @throws IOException if the staging files cannot be created
     */
    public StagedPyramidServer(
            ImageServer<BufferedImage> base,
            int tileSize,
            double[] downsamples,
            Path stagingDir,
            BooleanSupplier canceled)
            throws IOException {
        if (base.getPixelType() != PixelType.FLOAT32) {
            throw new IllegalArgumentException("Staged pyramids hold float32 pixels, not " + base.getPixelType());
        }
        if (downsamples.length == 0 || downsamples[0] != 1.0) {
            throw new IllegalArgumentException("The first downsample must be 1");
        }
        this.base = base;
        this.downsamples = downsamples.clone();
        this.stagingDir = stagingDir;
        this.canceled = canceled == null ? () -> false : canceled;
        this.bands = base.nChannels();
        this.metadata = new ImageServerMetadata.Builder(base.getMetadata())
                .preferredTileSize(tileSize, tileSize)
                .levelsFromDownsamples(downsamples)
                .build();
        this.colorModel = ColorModelFactory.createColorModel(PixelType.FLOAT32, metadata.getChannels());
        int n = downsamples.length;
        channels = new FileChannel[n];
        slotBytes = new long[n];
        offered = new AtomicIntegerArray[n];
        staged = new AtomicIntegerArray[n];
        served = new AtomicIntegerArray[n];
        servedCount = new AtomicInteger[n];
        tilesPerLevel = new int[n];
        Files.createDirectories(stagingDir);
        TileRequestManager trm = getTileRequestManager();
        for (int level = 0; level < n; level++) {
            Collection<TileRequest> tiles = trm.getTileRequestsForLevel(level);
            tilesPerLevel[level] = tiles.size();
            offered[level] = new AtomicIntegerArray(tiles.size());
            staged[level] = new AtomicIntegerArray(tiles.size());
            served[level] = new AtomicIntegerArray(tiles.size());
            servedCount[level] = new AtomicInteger();
            int slot = 0;
            for (TileRequest tile : tiles) {
                slotOf.put(tile.getRegionRequest(), slot++);
            }
        }
        try {
            for (int level = 1; level < n; level++) {
                slotBytes[level] = (long) tileSize * tileSize * bands * Float.BYTES;
                for (TileRequest parent : trm.getTileRequestsForLevel(level)) {
                    RegionRequest above = parent.getRegionRequest().updateDownsample(downsamples[level - 1]);
                    List<RegionRequest> kids = new ArrayList<>();
                    for (TileRequest child : trm.getTileRequests(above)) {
                        if (parentOf.put(child.getRegionRequest(), parent) != null) {
                            throw new IOException("Tile " + child + " belongs to two lower-level tiles");
                        }
                        kids.add(child.getRegionRequest());
                    }
                    childrenOf.put(parent.getRegionRequest(), kids);
                    missing.put(parent.getRegionRequest(), new AtomicInteger(kids.size()));
                }
                channels[level] = FileChannel.open(
                        stagingFile(level),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            closeQuietly();
            throw e;
        }
    }

    @Override
    protected BufferedImage readTile(TileRequest tileRequest) throws IOException {
        if (canceled.getAsBoolean()) {
            return zeros(tileRequest.getTileWidth(), tileRequest.getTileHeight());
        }
        try {
            BufferedImage img = read(tileRequest);
            offer(tileRequest.getRegionRequest(), img);
            return img;
        } catch (IOException | RuntimeException e) {
            if (canceled.getAsBoolean()) {
                // A tile whose Python process was restarted by the cancel.
                return zeros(tileRequest.getTileWidth(), tileRequest.getTileHeight());
            }
            if (failures.incrementAndGet() == 1) {
                firstFailure = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            throw e;
        }
    }

    private BufferedImage read(TileRequest tileRequest) throws IOException {
        int level = tileRequest.getLevel();
        levelReached.accumulateAndGet(level, Math::max);
        RegionRequest request = tileRequest.getRegionRequest();
        if (level == 0) {
            return base.readRegion(request.updatePath(base.getPath()));
        }
        int slot = slotOf.get(request);
        BufferedImage img = staged[level].get(slot) == 1 ? readStaged(level, slot, tileRequest) : null;
        if (img == null) {
            fallbacks.incrementAndGet();
            img = fallback().readRegion(request.updatePath(fallback().getPath()));
        }
        if (served[level].compareAndSet(slot, 0, 1) && servedCount[level].incrementAndGet() == tilesPerLevel[level]) {
            deleteLevel(level);
        }
        return img;
    }

    /** QuPath's own pyramid over the same base: the reference the staged levels reproduce. */
    private ImageServer<BufferedImage> fallback() {
        ImageServer<BufferedImage> s = fallbackServer;
        if (s == null) {
            synchronized (this) {
                s = fallbackServer;
                if (s == null) {
                    s = ImageServers.pyramidalizeTiled(
                            base, metadata.getPreferredTileWidth(), metadata.getPreferredTileHeight(), downsamples);
                    fallbackServer = s;
                }
            }
        }
        return s;
    }

    /** Holds a level k-1 tile until its group is complete, then stages the level k tile. */
    private void offer(RegionRequest child, BufferedImage img) throws IOException {
        TileRequest parent = parentOf.get(child);
        if (parent == null || img == null) {
            return;
        }
        int level = parent.getLevel() - 1;
        if (!offered[level].compareAndSet(slotOf.get(child), 0, 1)) {
            return; // read twice; already counted
        }
        pending.put(child, img);
        peakPendingBytes.accumulateAndGet(pendingBytes.addAndGet(bytes(img)), Math::max);
        if (missing.get(parent.getRegionRequest()).decrementAndGet() > 0) {
            return;
        }
        try {
            writeStaged(parent, downsample(parent));
        } finally {
            for (RegionRequest kid : childrenOf.get(parent.getRegionRequest())) {
                BufferedImage gone = pending.remove(kid);
                if (gone != null) {
                    pendingBytes.addAndGet(-bytes(gone));
                }
            }
        }
    }

    /**
     * A level k tile from the level k-1 tiles held in {@link #pending}, as {@code
     * PyramidGeneratingImageServer.readTile} computes it.
     */
    private BufferedImage downsample(TileRequest tile) throws IOException {
        int level = tile.getLevel();
        RegionRequest request = tile.getRegionRequest();
        double closestOriginal = ServerTools.getPreferredDownsampleFactor(base, request.getDownsample());
        if (closestOriginal >= downsamples[level - 1]) {
            // QuPath reads this level from the base server, whose readRegion composes the level-0
            // region and resizes it to round(size / downsample).
            BufferedImage composed = readRegion(request.updateDownsample(closestOriginal));
            int width = (int) Math.max(1, Math.round(request.getWidth() / request.getDownsample()));
            int height = (int) Math.max(1, Math.round(request.getHeight() / request.getDownsample()));
            if (composed.getWidth() == width && composed.getHeight() == height) {
                return composed;
            }
            return BufferedImageTools.resize(composed, width, height, allowSmoothInterpolation());
        }
        BufferedImage above = readRegion(request.updateDownsample(downsamples[level - 1]));
        return BufferedImageTools.resize(above, tile.getTileWidth(), tile.getTileHeight(), allowSmoothInterpolation());
    }

    private void writeStaged(TileRequest tile, BufferedImage img) throws IOException {
        int level = tile.getLevel();
        int w = img.getWidth();
        int h = img.getHeight();
        if (w != tile.getTileWidth() || h != tile.getTileHeight()) {
            throw new IOException("Staged tile " + tile + " came out " + w + " x " + h);
        }
        Raster raster = img.getRaster();
        ByteBuffer buf = ByteBuffer.allocate(w * h * bands * Float.BYTES).order(ByteOrder.nativeOrder());
        FloatBuffer fb = buf.asFloatBuffer();
        float[] band = new float[w * h];
        for (int b = 0; b < bands; b++) {
            raster.getSamples(0, 0, w, h, b, band);
            fb.put(band);
        }
        int slot = slotOf.get(tile.getRegionRequest());
        long pos = slot * slotBytes[level];
        FileChannel ch = channels[level];
        while (buf.hasRemaining()) {
            pos += ch.write(buf, pos);
        }
        staged[level].set(slot, 1);
        peakStagedBytes.accumulateAndGet(stagedBytes.addAndGet(buf.capacity()), Math::max);
    }

    /** @return the staged tile, or null when its level was already deleted */
    private BufferedImage readStaged(int level, int slot, TileRequest tile) throws IOException {
        if (deletedLevels.contains(level)) {
            return null;
        }
        int w = tile.getTileWidth();
        int h = tile.getTileHeight();
        ByteBuffer buf = ByteBuffer.allocate(w * h * bands * Float.BYTES).order(ByteOrder.nativeOrder());
        long pos = slot * slotBytes[level];
        try {
            while (buf.hasRemaining()) {
                int r = channels[level].read(buf, pos);
                if (r < 0) {
                    throw new IOException("Staged level " + level + " ends before tile " + tile);
                }
                pos += r;
            }
        } catch (ClosedChannelException e) {
            return null; // deleted meanwhile; a repeated read of an already written tile
        }
        buf.flip();
        FloatBuffer fb = buf.asFloatBuffer();
        float[][] data = new float[bands][w * h];
        for (int b = 0; b < bands; b++) {
            fb.get(data[b]);
        }
        return image(data, w, h);
    }

    private BufferedImage zeros(int w, int h) {
        return image(new float[bands][w * h], w, h);
    }

    private BufferedImage image(float[][] data, int w, int h) {
        WritableRaster raster = Raster.createWritableRaster(
                new BandedSampleModel(DataBuffer.TYPE_FLOAT, w, h, bands), new DataBufferFloat(data, w * h), null);
        return new BufferedImage(colorModel, raster, false, null);
    }

    private long bytes(BufferedImage img) {
        return (long) img.getWidth() * img.getHeight() * bands * Float.BYTES;
    }

    private Path stagingFile(int level) {
        return stagingDir.resolve("level" + level + ".raw");
    }

    private void deleteLevel(int level) throws IOException {
        if (!deletedLevels.add(level) || channels[level] == null) {
            return;
        }
        channels[level].close(); // Windows cannot delete an open file
        Path p = stagingFile(level);
        long size = Files.exists(p) ? Files.size(p) : 0;
        Files.deleteIfExists(p);
        stagedBytes.addAndGet(-size);
    }

    /** @return the highest level the writer has asked for so far (0 while level 0 is written) */
    public int levelReached() {
        return levelReached.get();
    }

    /** @return level k tiles that were not staged and came from QuPath's own pyramid instead */
    public long fallbacks() {
        return fallbacks.get();
    }

    /** @return tile reads that failed (the writer logs these and goes on, so the caller must check) */
    public long failures() {
        return failures.get();
    }

    /** @return the first failure's message, or null */
    public String firstFailure() {
        return firstFailure;
    }

    /** @return one line for the run log */
    public String describe() {
        return String.format(
                Locale.ROOT,
                "staged pyramid: %d levels, peak %.0f MB of tiles held, peak %.0f MB staged, %d tiles from "
                        + "QuPath's own pyramid",
                downsamples.length,
                peakPendingBytes.get() / 1e6,
                peakStagedBytes.get() / 1e6,
                fallbacks.get());
    }

    /** Deletes the staging files and folder. */
    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        IOException first = null;
        for (int level = 1; level < channels.length; level++) {
            try {
                deleteLevel(level);
            } catch (IOException e) {
                first = first == null ? e : first;
            }
        }
        pending.clear();
        try {
            Files.deleteIfExists(stagingDir);
        } catch (IOException e) {
            first = first == null ? e : first;
        }
        if (fallbackServer != null) {
            try {
                fallbackServer.close();
            } catch (Exception e) {
                logger.debug("Closing the fallback pyramid: {}", e.getMessage());
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private void closeQuietly() {
        try {
            close();
        } catch (IOException e) {
            logger.warn("Could not remove the staging folder {}: {}", stagingDir, e.getMessage());
        }
    }

    /** Only the pending tiles; every key is "present" so the superclass never pre-reads a region. */
    private final Map<RegionRequest, BufferedImage> cacheView = new AbstractMap<>() {
        @Override
        public BufferedImage get(Object key) {
            return pending.get(key);
        }

        @Override
        public boolean containsKey(Object key) {
            return true;
        }

        @Override
        public BufferedImage put(RegionRequest key, BufferedImage value) {
            return null;
        }

        @Override
        public Set<Entry<RegionRequest, BufferedImage>> entrySet() {
            return pending.entrySet();
        }
    };

    /**
     * Each level's tiles in two-row bands, column by column, so a 2 x 2 group is complete after
     * four consecutive tiles and the tiles held do not grow with the image width.
     */
    @Override
    public synchronized TileRequestManager getTileRequestManager() {
        TileRequestManager plain = super.getTileRequestManager();
        if (banded == null || bandedFor != plain) {
            bandedFor = plain;
            int band = 2 * getMetadata().getPreferredTileHeight();
            banded = new TileRequestManager() {
                @Override
                public Collection<TileRequest> getAllTileRequests() {
                    return plain.getAllTileRequests();
                }

                @Override
                public Collection<TileRequest> getTileRequestsForLevel(int level) {
                    List<TileRequest> list = new ArrayList<>(plain.getTileRequestsForLevel(level));
                    list.sort(Comparator.comparingInt(TileRequest::getT)
                            .thenComparingInt(TileRequest::getZ)
                            .thenComparingInt(tr -> tr.getTileY() / band)
                            .thenComparingInt(TileRequest::getTileX)
                            .thenComparingInt(TileRequest::getTileY));
                    return list;
                }

                @Override
                public Collection<TileRequest> getTileRequests(RegionRequest request) {
                    return plain.getTileRequests(request);
                }

                @Override
                public TileRequest getTileRequest(int level, int x, int y, int z, int t) {
                    return plain.getTileRequest(level, x, y, z, t);
                }
            };
        }
        return banded;
    }

    @Override
    protected Map<RegionRequest, BufferedImage> getCache() {
        return cacheView;
    }

    @Override
    protected ServerBuilder<BufferedImage> createServerBuilder() {
        return null;
    }

    @Override
    protected String createID() {
        return "staged-pyramid:" + base.getPath();
    }

    @Override
    public Collection<URI> getURIs() {
        return base.getURIs();
    }

    @Override
    public String getServerType() {
        return "Staged pyramid (" + base.getServerType() + ")";
    }

    @Override
    public ImageServerMetadata getOriginalMetadata() {
        return metadata;
    }

    @Override
    protected boolean allowSmoothInterpolation() {
        // PyramidGeneratingImageServer asks the wrapped server.
        return base.getMetadata().getChannelType() != ImageServerMetadata.ChannelType.CLASSIFICATION;
    }
}
