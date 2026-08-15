package net.caffeinemc.mods.sodium.client.render.chunk.lists;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/**
 * Collects visible sections into caller-local {@link ChunkRenderList} instances, one per
 * touched region, instead of each region's own shared {@link RenderRegion#getRenderList()}.
 *
 * <p>{@link VisibleChunkCollector} (used by the primary camera's own traversal, sync and async
 * alike) intentionally reuses that shared, region-owned list across calls within the same
 * frame, gated by a frame-number check on {@link ChunkRenderList#getLastVisibleFrame()}: that's
 * correct and desired when every caller within a frame describes the same camera. It is not
 * safe for a second, independent camera's traversal (e.g. a shadow/light view) sharing the same
 * frame number -- a region visible to both cameras would either have the second traversal's
 * sections silently appended onto the first's list (both cameras end up sharing one, wrong,
 * merged list, which can also overflow the region's fixed section capacity and throw), or the
 * second traversal's reset silently discards and replaces the first's data, depending on call
 * order. This collector avoids the shared list entirely: a fresh {@link ChunkRenderList} is
 * built per touched region on every call, so it cannot corrupt or be corrupted by the primary
 * camera's own traversal no matter the call order or frame number.
 *
 * <p>This intentionally does not extend {@link net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob}-adjacent
 * task collection the way {@link FallbackVisibleChunkCollector} does -- a one-off second-camera
 * visibility query has no business scheduling primary-camera chunk build/upload work.
 *
 * <p>{@link #createRenderLists(Viewport)} deliberately does not call {@link
 * ChunkRenderList#prepareForRender}, unlike {@link RenderListProvider#createRenderLists}: that
 * method can call {@link RenderRegion#clearAllCachedBatches()}, which would invalidate the
 * primary camera's cached {@link net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch}
 * for any region both cameras touch. See {@code SodiumWorldRenderer.renderLayer(..., SortedRenderLists)}
 * for the related hazard at draw time and what a caller must do about it.
 */
public class IndependentViewportCollector implements CoordinateSectionVisitor {
    private final RenderRegionManager regions;
    private final Map<RenderRegion, ChunkRenderList> lists = new HashMap<>();

    public IndependentViewportCollector(RenderRegionManager regions) {
        this.regions = regions;
    }

    @Override
    public void visit(int x, int y, int z) {
        var region = this.regions.getForChunk(x, y, z);

        if (region == null) {
            return;
        }

        int rX = x & (RenderRegion.REGION_WIDTH - 1);
        int rY = y & (RenderRegion.REGION_HEIGHT - 1);
        int rZ = z & (RenderRegion.REGION_LENGTH - 1);
        var sectionIndex = LocalSectionIndex.pack(rX, rY, rZ);

        // Flags don't need to be checked here since only sections with contents are added to
        // the tree being traversed -- same as VisibleChunkCollector.visit.
        this.lists.computeIfAbsent(region, ChunkRenderList::new).add(sectionIndex);
    }

    public SortedRenderLists createRenderLists(Viewport viewport) {
        var sectionPos = viewport.getChunkCoord();
        var cameraX = sectionPos.getX() >> RenderRegion.REGION_WIDTH_SH;
        var cameraY = sectionPos.getY() >> RenderRegion.REGION_HEIGHT_SH;
        var cameraZ = sectionPos.getZ() >> RenderRegion.REGION_LENGTH_SH;

        // Sorted by distance to this viewport's own chunk coordinate, same rationale as
        // RenderListProvider.createRenderLists (fixes rare region ordering problems); a plain
        // allocating sort instead of that method's reusable scratch-array approach, since this
        // is a one-off per-call traversal, not the primary camera's every-frame hot path.
        var sorted = new ArrayList<>(this.lists.values());
        sorted.sort(Comparator.comparingInt(list -> {
            var region = list.getRegion();
            var x = Math.abs(region.getX() - cameraX);
            var y = Math.abs(region.getY() - cameraY);
            var z = Math.abs(region.getZ() - cameraZ);
            return x + y + z;
        }));

        return new SortedRenderLists(new ObjectArrayList<>(sorted));
    }
}
