package dev.engine_room.flywheel.backend.engine.embed;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraft.core.Vec3i;

/**
 * Covers the ACTIVE / FROZEN / DESTROYING state machine on EmbeddedEnvironment.
 * Engine reference is null because the paths under test never dereference it.
 */
class EmbedLifecycleTest {
	private static final Vec3i ORIGIN = Vec3i.ZERO;

	@Test
	void newEmbeddingIsActive() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.ACTIVE, env.lifecycleState());
		Assertions.assertFalse(env.isFrozen());
		Assertions.assertFalse(env.isDeleted());
	}

	@Test
	void freezeMovesToFrozen() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.freeze();
		Assertions.assertTrue(env.isFrozen());
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.FROZEN, env.lifecycleState());
	}

	@Test
	void unfreezeReturnsToActive() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.freeze();
		env.unfreeze();
		Assertions.assertFalse(env.isFrozen());
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.ACTIVE, env.lifecycleState());
	}

	@Test
	void freezeIsIdempotent() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.freeze();
		env.freeze();
		env.freeze();
		Assertions.assertTrue(env.isFrozen());
	}

	@Test
	void unfreezeOnActiveIsNoOp() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.unfreeze();
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.ACTIVE, env.lifecycleState());
	}

	@Test
	void deleteMovesToDestroying() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.delete();
		Assertions.assertTrue(env.isDeleted());
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.DESTROYING, env.lifecycleState());
	}

	@Test
	void freezeAfterDeleteDoesNotReanimate() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.delete();
		env.freeze();
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.DESTROYING, env.lifecycleState(),
				"freeze should not pull a destroyed embedding back into FROZEN");
	}

	@Test
	void unfreezeAfterDeleteDoesNotReanimate() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		env.delete();
		env.unfreeze();
		Assertions.assertEquals(EmbeddedEnvironment.LifecycleState.DESTROYING, env.lifecycleState());
	}

	@Test
	void frozenEmbeddingStillAcceptsTransforms() {
		// Marking dirty under freeze is intentional: when unfrozen, the next flush
		// picks up accumulated transform changes.
		var env = new EmbeddedEnvironment(null, ORIGIN);
		long ptr = allocScratch();
		try {
			env.flush(ptr);
			Assertions.assertFalse(env.isDirty());

			env.freeze();
			env.transforms(new Matrix4f().translate(1, 0, 0), new Matrix3f().identity());
			Assertions.assertTrue(env.isDirty(),
					"frozen embedding should still accept transforms; dirty bit accumulates for the eventual unfreeze");
		} finally {
			freeScratch(ptr);
		}
	}

	@Test
	void freezePropagatesToWholeSubtree() {
		// freeze() is a subtree operation — the whole branch transitions together.
		// This is the variant-B contract: keeping a frozen ancestor and an active
		// descendant in sync would require active children to read the parent's
		// last-flushed pose, which composeMatrices doesn't do.
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		var b = new EmbeddedEnvironment(null, ORIGIN, a);
		var sibling = new EmbeddedEnvironment(null, ORIGIN);  // unrelated tree

		root.freeze();

		Assertions.assertTrue(root.isFrozen());
		Assertions.assertTrue(a.isFrozen(), "child of frozen root should be frozen");
		Assertions.assertTrue(b.isFrozen(), "grandchild of frozen root should be frozen");
		Assertions.assertFalse(sibling.isFrozen(),
				"unrelated embedding outside the subtree must not be affected");
	}

	@Test
	void unfreezePropagatesToWholeSubtree() {
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		var b = new EmbeddedEnvironment(null, ORIGIN, a);

		root.freeze();
		root.unfreeze();

		Assertions.assertFalse(root.isFrozen());
		Assertions.assertFalse(a.isFrozen());
		Assertions.assertFalse(b.isFrozen());
	}

	@Test
	void frozenSubtreePropagatesDirtyOnTransforms() {
		// Even though the whole subtree is FROZEN, dirty bits still propagate so
		// that on unfreeze the next flush picks up the accumulated changes.
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var child = new EmbeddedEnvironment(null, ORIGIN, root);

		long ptr = allocScratch();
		try {
			root.flush(ptr);
			child.flush(ptr);

			root.freeze();
			Assertions.assertTrue(child.isFrozen(), "freeze propagates");

			root.transforms(new Matrix4f().translate(1, 0, 0), new Matrix3f().identity());
			Assertions.assertTrue(root.isDirty(), "frozen root keeps the dirty bit for its eventual unfreeze");
			Assertions.assertTrue(child.isDirty(), "frozen descendants accumulate dirty bits too");
		} finally {
			freeScratch(ptr);
		}
	}

	@Test
	void deleteUnlinksFromParent() {
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var child = new EmbeddedEnvironment(null, ORIGIN, root);
		child.delete();
		Assertions.assertFalse(root.children().contains(child));
		Assertions.assertTrue(child.isDeleted());
	}

	private static long allocScratch() {
		return org.lwjgl.system.MemoryUtil.nmemAlloc(EnvironmentStorage.MATRIX_SIZE_BYTES);
	}

	private static void freeScratch(long ptr) {
		org.lwjgl.system.MemoryUtil.nmemFree(ptr);
	}
}
