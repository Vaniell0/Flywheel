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
 *
 * <h2>Lifecycle</h2>
 * <p>An embedding moves through three states: {@code ACTIVE} (the default — flushes its composed
 * matrix every frame and draws normally), {@code FROZEN} (still drawn against its last flushed
 * matrix, but {@link #transforms} updates and per-frame flushing are skipped), and
 * {@code DESTROYING} (marked for collection; cleanup happens on the next storage flush).</p>
 *
 * <p>Use {@link #freeze} on a Visual that has gone idle (e.g. a chunk-unloaded contraption that
 * should keep its frozen pose visible until the chunk reloads or the embedding is deleted),
 * and {@link #unfreeze} to resume updates. Both calls are no-ops if the embedding is already in
 * the requested state.</p>
 */
@BackendImplemented
public interface VisualEmbedding extends VisualizationContext {
	/**
	 * Set the transformation matrices for the embedding.
	 *
	 * @param pose   The model matrix.
	 * @param normal The normal matrix.
	 */
	void transforms(Matrix4fc pose, Matrix3fc normal);

	/**
	 * Pause flushing for this embedding and every transitive descendant. The last flushed
	 * matrices are retained so the subtree continues to render in place. {@link #transforms}
	 * calls are still accepted while frozen and propagate dirty bits down; the next flush
	 * after {@link #unfreeze} picks them up.
	 *
	 * <p>Idempotent. Refuses to reanimate an embedding that has already been deleted.
	 */
	void freeze();

	/**
	 * Resume flushing for a subtree previously {@link #freeze frozen}. Propagates down to
	 * descendants the same way {@link #freeze} does, so the entire subtree thaws together.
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
