package dev.engine_room.flywheel.backend.engine.embed;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.Instancer;
import dev.engine_room.flywheel.api.instance.InstancerProvider;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.backend.compile.ContextShader;
import dev.engine_room.flywheel.backend.engine.EngineImpl;
import dev.engine_room.flywheel.backend.gl.shader.GlProgram;
import dev.engine_room.flywheel.lib.util.ExtraMemoryOps;
import net.minecraft.core.Vec3i;

public class EmbeddedEnvironment implements VisualEmbedding, Environment {
	private final EngineImpl engine;
	private final Vec3i renderOrigin;
	@Nullable
	private final EmbeddedEnvironment parent;
	private final InstancerProvider instancerProvider;
	/**
	 * Embeddings created from this one as their parent. Concurrent set since
	 * embeddings may be created or deleted from worker threads.
	 */
	private final Set<EmbeddedEnvironment> children = ConcurrentHashMap.newKeySet();

	private final Matrix4f pose = new Matrix4f();
	private final Matrix3f normal = new Matrix3f();
	private final Matrix4f poseComposed = new Matrix4f();
	private final Matrix3f normalComposed = new Matrix3f();

	public int matrixIndex = 0;

	/**
	 * Lifecycle state machine: ACTIVE (flushes and draws), FROZEN (draws against last
	 * flush; flush is skipped until unfrozen), DESTROYING (marked for collection on
	 * the next storage flush). Held in an AtomicReference so transitions can be
	 * compareAndSet — read-then-write on a plain volatile would let two concurrent
	 * freeze/delete callers race to leave the embedding in the wrong state and leak
	 * its arena slot.
	 */
	private final AtomicReference<LifecycleState> lifecycleState = new AtomicReference<>(LifecycleState.ACTIVE);
	/**
	 * True when either {@link #transforms} has been called since the last flush, or
	 * an ancestor has had {@link #transforms} called and propagated the bit down.
	 * New embeddings start dirty so their first flush populates a fresh slot in the
	 * matrix arena (which otherwise reads as the reserved identity).
	 *
	 * <p>Volatile because flush is read by the render thread while transforms can be
	 * called from worker threads owning their visual.
	 */
	private volatile boolean dirty = true;

	public enum LifecycleState {
		ACTIVE, FROZEN, DESTROYING
	}

	public EmbeddedEnvironment(EngineImpl engine, Vec3i renderOrigin, @Nullable EmbeddedEnvironment parent) {
		this.engine = engine;
		this.renderOrigin = renderOrigin;
		this.parent = parent;

		instancerProvider = new InstancerProvider() {
			@Override
			public <I extends Instance> Instancer<I> instancer(InstanceType<I> type, Model model, int bias) {
				// Kinda cursed usage of anonymous classes here, but it does the job.
				return engine.instancer(EmbeddedEnvironment.this, type, model, bias);
			}
		};

		// Publish ourselves into the parent's children set last, after every other
		// field is initialised. Without this ordering, another thread observing the
		// child via parent.children may see a partially-constructed instance — the
		// JMM doesn't guarantee non-final field visibility before constructor exit.
		if (parent != null) {
			parent.children.add(this);
		}
	}

	public EmbeddedEnvironment(EngineImpl engine, Vec3i renderOrigin) {
		this(engine, renderOrigin, null);
	}

	@Override
	public void transforms(Matrix4fc pose, Matrix3fc normal) {
		this.pose.set(pose);
		this.normal.set(normal);
		markDirty();
	}

	/**
	 * Mark this embedding and every transitive descendant as dirty. Must propagate
	 * down because {@link #composeMatrices} multiplies parent's composed matrix with
	 * each descendant's local pose; a transform change here invalidates everyone
	 * below but leaves ancestors alone.
	 */
	private void markDirty() {
		dirty = true;
		for (var child : children) {
			child.markDirty();
		}
	}

	public boolean isDirty() {
		return dirty;
	}

	@Override
	public InstancerProvider instancerProvider() {
		return instancerProvider;
	}

	@Override
	public Vec3i renderOrigin() {
		return renderOrigin;
	}

	@Override
	public VisualEmbedding createEmbedding(Vec3i renderOrigin) {
		var out = new EmbeddedEnvironment(engine, renderOrigin, this);
		engine.environmentStorage()
				.track(out);
		return out;
	}

	@Override
	public ContextShader contextShader() {
		return ContextShader.EMBEDDED;
	}

	@Override
	public void setupDraw(GlProgram program) {
		program.setMat4(EmbeddingUniforms.MODEL_MATRIX, poseComposed);
		program.setMat3(EmbeddingUniforms.NORMAL_MATRIX, normalComposed);
	}

	@Override
	public int matrixIndex() {
		return matrixIndex;
	}

	public void flush(long ptr) {
		poseComposed.identity();
		normalComposed.identity();

		composeMatrices(poseComposed, normalComposed);

		ExtraMemoryOps.putMatrix4f(ptr, poseComposed);
		ExtraMemoryOps.putMatrix3fPadded(ptr + 16 * Float.BYTES, normalComposed);

		dirty = false;
	}

	void composeMatrices(Matrix4f pose, Matrix3f normal) {
		if (parent != null) {
			parent.composeMatrices(pose, normal);
			pose.mul(this.pose);
			normal.mul(this.normal);
		} else {
			pose.set(this.pose);
			normal.set(this.normal);
		}
	}

	public boolean isDeleted() {
		return lifecycleState.get() == LifecycleState.DESTROYING;
	}

	public boolean isFrozen() {
		return lifecycleState.get() == LifecycleState.FROZEN;
	}

	public LifecycleState lifecycleState() {
		return lifecycleState.get();
	}

	@Nullable
	public EmbeddedEnvironment parent() {
		return parent;
	}

	/**
	 * Live view of this embedding's direct children.
	 *
	 * <p>Used by code that needs to walk a subtree (e.g. lifecycle propagation,
	 * covering-bound recompute). Callers must tolerate concurrent modification.
	 */
	public Set<EmbeddedEnvironment> children() {
		return children;
	}

	/**
	 * Called by visuals
	 */
	@Override
	public void delete() {
		// DESTROYING is terminal — overwrite anything except a previous DESTROYING.
		// getAndSet returns the prior state; we only run cleanup once on the first
		// caller that flipped the state.
		LifecycleState prev = lifecycleState.getAndSet(LifecycleState.DESTROYING);
		if (prev != LifecycleState.DESTROYING && parent != null) {
			parent.children.remove(this);
		}
	}

	@Override
	public void freeze() {
		// CAS ACTIVE→FROZEN. Idempotent (no-op on FROZEN/DESTROYING). On success,
		// propagate down: the whole subtree freezes together so a frozen ancestor
		// can never accept transforms() while an active descendant continues to
		// compose against the new pose — that would visually desync them.
		if (lifecycleState.compareAndSet(LifecycleState.ACTIVE, LifecycleState.FROZEN)) {
			for (var child : children) {
				child.freeze();
			}
		}
	}

	@Override
	public void unfreeze() {
		// Inverse of freeze: thaw the subtree together.
		if (lifecycleState.compareAndSet(LifecycleState.FROZEN, LifecycleState.ACTIVE)) {
			for (var child : children) {
				child.unfreeze();
			}
		}
	}
}
