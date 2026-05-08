package dev.engine_room.flywheel.api.visualization;

import org.joml.Matrix3fc;
import org.joml.Matrix4fc;

import dev.engine_room.flywheel.api.backend.BackendImplemented;

/**
 * A visualization context that can apply a transformation to instances created through its instancer provider.
 *
 * <p>This is intended to be used for large meta-visuals that may be composed of many block entities or entities.
 * Invoking a visualizer with a VisualEmbedding will create a "subvisual". The parent visual is responsible for managing
 * the lifecycle of subvisuals: deleting them, and optionally invoking their frame and tick plans. Subvisuals exist in
 * the real world from their perspective, and in general visuals should not care if they are within a VisualEmbedding.
 * However, if a visual wants to check it can use {@code instanceof VisualEmbedding} on its VisualizationContext.</p>
 */
/**
 * <h2>Lifecycle</h2>
 * <p>An embedding moves through three states: {@code ACTIVE} (the default — flushes its
 * composed matrix every frame and draws normally), {@code FROZEN} (still drawn against
 * its last flushed matrices; {@link #transforms} is rejected and per-frame flushing is
 * skipped), and {@code DESTROYING} (marked for collection on the next storage flush).</p>
 *
 * <p>Use {@link #freeze} on a Visual that has gone idle (e.g. a chunk-unloaded contraption
 * that should keep its frozen pose visible until reload), and {@link #unfreeze} to resume.
 * Both calls apply to <em>this embedding only</em> — descendants are unaffected. To freeze
 * a whole subtree, freeze each leaf and walk up.</p>
 */
@BackendImplemented
public interface VisualEmbedding extends VisualizationContext {
	/**
	 * Set the transformation matrices for the embedding. While the embedding is
	 * {@link #freeze frozen}, this is a no-op — the call returns without mutating
	 * pose, normal, or the dirty bit.
	 *
	 * @param pose   The model matrix.
	 * @param normal The normal matrix.
	 */
	void transforms(Matrix4fc pose, Matrix3fc normal);

	/**
	 * Pause flushing for this embedding without dropping its draw. The last flushed
	 * matrices are retained, so the embedding continues to render in place.
	 * {@link #transforms} calls are dropped while frozen — caller must
	 * {@link #unfreeze} before resuming pose updates.
	 *
	 * <p>Idempotent. Refuses to reanimate an embedding that has already been deleted.
	 */
	void freeze();

	/**
	 * Resume flushing for an embedding that was previously {@link #freeze frozen}.
	 */
	void unfreeze();

	/**
	 * Delete this embedding.
	 *
	 * <p>After this method exits, the embedding will continue to function in the state it was in before
	 * this method was called. Once all child instancers are deleted, the resources owned by this embedding
	 * will be freed. Creating new instancers after calling this method will throw an error.</p>
	 */
	void delete();
}
