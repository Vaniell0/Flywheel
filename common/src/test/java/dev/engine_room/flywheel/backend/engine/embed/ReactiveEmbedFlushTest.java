package dev.engine_room.flywheel.backend.engine.embed;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraft.core.Vec3i;

/**
 * Covers reactive flushing: dirty bit semantics, propagation direction, and that
 * flush clears the bit. Engine reference is null because constructor and the
 * paths under test never dereference it.
 */
class ReactiveEmbedFlushTest {
	private static final Vec3i ORIGIN = Vec3i.ZERO;

	@Test
	void newEmbeddingStartsDirty() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		Assertions.assertTrue(env.isDirty(),
				"a fresh embedding must be dirty so its first flush populates a slot");
	}

	@Test
	void flushClearsDirty() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		long fakePtr = allocScratch();
		try {
			env.flush(fakePtr);
			Assertions.assertFalse(env.isDirty(), "flush should clear the dirty bit");
		} finally {
			freeScratch(fakePtr);
		}
	}

	@Test
	void transformsReDirties() {
		var env = new EmbeddedEnvironment(null, ORIGIN);
		long fakePtr = allocScratch();
		try {
			env.flush(fakePtr);
			Assertions.assertFalse(env.isDirty());

			env.transforms(new Matrix4f().translate(1, 2, 3), new Matrix3f().identity());
			Assertions.assertTrue(env.isDirty(),
					"transforms() must mark the embedding dirty again");
		} finally {
			freeScratch(fakePtr);
		}
	}

	@Test
	void dirtyPropagatesDownToAllDescendants() {
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		var b = new EmbeddedEnvironment(null, ORIGIN, a);
		var c = new EmbeddedEnvironment(null, ORIGIN, b);

		long ptr = allocScratch();
		try {
			// Flush all to clean state.
			root.flush(ptr);
			a.flush(ptr);
			b.flush(ptr);
			c.flush(ptr);
			Assertions.assertFalse(root.isDirty());
			Assertions.assertFalse(a.isDirty());
			Assertions.assertFalse(b.isDirty());
			Assertions.assertFalse(c.isDirty());

			// Touch the root: every descendant's composed matrix is now stale.
			root.transforms(new Matrix4f().translate(7, 0, 0), new Matrix3f().identity());

			Assertions.assertTrue(root.isDirty());
			Assertions.assertTrue(a.isDirty(), "child of touched root should be dirty");
			Assertions.assertTrue(b.isDirty(), "grandchild of touched root should be dirty");
			Assertions.assertTrue(c.isDirty(), "great-grandchild of touched root should be dirty");
		} finally {
			freeScratch(ptr);
		}
	}

	@Test
	void touchingALeafDoesNotDirtyAncestors() {
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		var b = new EmbeddedEnvironment(null, ORIGIN, a);

		long ptr = allocScratch();
		try {
			root.flush(ptr);
			a.flush(ptr);
			b.flush(ptr);

			// Touch only the leaf.
			b.transforms(new Matrix4f().scale(2), new Matrix3f().identity());

			Assertions.assertTrue(b.isDirty());
			Assertions.assertFalse(a.isDirty(), "ancestor should not become dirty when leaf changes");
			Assertions.assertFalse(root.isDirty(), "root should not become dirty when leaf changes");
		} finally {
			freeScratch(ptr);
		}
	}

	@Test
	void touchingAMidNodeDirtiesItselfAndDescendantsOnly() {
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		var b = new EmbeddedEnvironment(null, ORIGIN, a);
		var c = new EmbeddedEnvironment(null, ORIGIN, b);

		long ptr = allocScratch();
		try {
			root.flush(ptr);
			a.flush(ptr);
			b.flush(ptr);
			c.flush(ptr);

			// Touch the middle: a and below are stale, root is unaffected.
			a.transforms(new Matrix4f().translate(0, 5, 0), new Matrix3f().identity());

			Assertions.assertFalse(root.isDirty());
			Assertions.assertTrue(a.isDirty());
			Assertions.assertTrue(b.isDirty());
			Assertions.assertTrue(c.isDirty());
		} finally {
			freeScratch(ptr);
		}
	}

	private static long allocScratch() {
		// EnvironmentStorage.MATRIX_SIZE_BYTES = (16 + 12) * 4 = 112 bytes per slot.
		return org.lwjgl.system.MemoryUtil.nmemAlloc(EnvironmentStorage.MATRIX_SIZE_BYTES);
	}

	private static void freeScratch(long ptr) {
		org.lwjgl.system.MemoryUtil.nmemFree(ptr);
	}
}
