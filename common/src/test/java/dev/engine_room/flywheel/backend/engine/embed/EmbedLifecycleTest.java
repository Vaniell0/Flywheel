package dev.engine_room.flywheel.backend.engine.embed;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraft.core.Vec3i;

/**
 * Variant A — block-transforms-while-frozen. freeze() applies only to this embedding;
 * descendants stay ACTIVE. The contract holds because transforms() is a no-op while
 * frozen, so a frozen parent's pose stays put and its active descendants compose
 * against an unchanging matrix.
 *
 * <p>Engine reference is null because the paths under test never dereference it.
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
	void transformsWhileFrozenIsNoOp() {
		// The variant-A contract: pose is preserved, dirty bit stays clean.
		var env = new EmbeddedEnvironment(null, ORIGIN);
		long ptr = allocScratch();
		try {
			env.flush(ptr);
			Assertions.assertFalse(env.isDirty());

			env.freeze();
			env.transforms(new Matrix4f().translate(1, 0, 0), new Matrix3f().identity());
			Assertions.assertFalse(env.isDirty(),
					"frozen embedding must drop transforms entirely — no dirty bit, no pose change");
		} finally {
			freeScratch(ptr);
		}
	}

	@Test
	void freezeIsLocalOnly() {
		// freeze() is a per-embedding operation. Children stay ACTIVE.
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var child = new EmbeddedEnvironment(null, ORIGIN, root);
		var grandchild = new EmbeddedEnvironment(null, ORIGIN, child);

		root.freeze();

		Assertions.assertTrue(root.isFrozen());
		Assertions.assertFalse(child.isFrozen(),
				"child of frozen root should remain ACTIVE — variant A does not propagate");
		Assertions.assertFalse(grandchild.isFrozen());
	}

	@Test
	void activeChildOfFrozenParentStillAcceptsTransforms() {
		// The active child can still update normally. Its compose walks parent.pose,
		// which stays fixed because the parent is frozen and rejects transforms.
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var child = new EmbeddedEnvironment(null, ORIGIN, root);

		long ptr = allocScratch();
		try {
			root.flush(ptr);
			child.flush(ptr);

			root.freeze();
			// Try to mutate the parent: ignored.
			root.transforms(new Matrix4f().translate(99, 99, 99), new Matrix3f().identity());
			Assertions.assertFalse(root.isDirty());

			// Active child accepts the transform.
			child.transforms(new Matrix4f().translate(1, 0, 0), new Matrix3f().identity());
			Assertions.assertTrue(child.isDirty(), "active child must still accept transforms");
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
