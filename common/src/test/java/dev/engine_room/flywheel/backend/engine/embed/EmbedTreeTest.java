package dev.engine_room.flywheel.backend.engine.embed;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraft.core.Vec3i;

/**
 * Covers the bidirectional embedding tree: parents track their children, deletion
 * removes the link, multiple children coexist, and matrix composition is unchanged
 * by the new bookkeeping. Engine reference is null because constructor and the
 * paths under test never dereference it.
 */
class EmbedTreeTest {
	private static final Vec3i ORIGIN = Vec3i.ZERO;

	@Test
	void parentTracksChild() {
		var parent = new EmbeddedEnvironment(null, ORIGIN);
		var child = new EmbeddedEnvironment(null, ORIGIN, parent);

		Assertions.assertSame(parent, child.parent(),
				"child should remember its parent");
		Assertions.assertTrue(parent.children().contains(child),
				"parent should hold its child after construction");
	}

	@Test
	void parentTracksManyChildren() {
		var parent = new EmbeddedEnvironment(null, ORIGIN);
		var c1 = new EmbeddedEnvironment(null, ORIGIN, parent);
		var c2 = new EmbeddedEnvironment(null, ORIGIN, parent);
		var c3 = new EmbeddedEnvironment(null, ORIGIN, parent);

		Assertions.assertEquals(3, parent.children().size());
		Assertions.assertTrue(parent.children().contains(c1));
		Assertions.assertTrue(parent.children().contains(c2));
		Assertions.assertTrue(parent.children().contains(c3));
	}

	@Test
	void deleteRemovesChildFromParent() {
		var parent = new EmbeddedEnvironment(null, ORIGIN);
		var child = new EmbeddedEnvironment(null, ORIGIN, parent);

		Assertions.assertTrue(parent.children().contains(child));
		child.delete();
		Assertions.assertFalse(parent.children().contains(child),
				"deleted child should be unlinked from parent");
		Assertions.assertTrue(child.isDeleted());
	}

	@Test
	void rootEmbeddingHasNoParent() {
		var root = new EmbeddedEnvironment(null, ORIGIN);

		Assertions.assertNull(root.parent());
		Assertions.assertTrue(root.children().isEmpty());
		// Deleting a root must not blow up despite having no parent to deregister from.
		root.delete();
		Assertions.assertTrue(root.isDeleted());
	}

	@Test
	void deepNestingComposesIdenticalMatrices() {
		// Build a chain root → a → b → c with non-identity transforms at each level
		// and verify composed matrices match a manually-walked product. The new
		// children-set should not perturb composeMatrices.
		var root = new EmbeddedEnvironment(null, ORIGIN);
		root.transforms(new Matrix4f().translate(1, 0, 0), new Matrix3f().rotateX(0.1f));

		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		a.transforms(new Matrix4f().translate(0, 2, 0), new Matrix3f().rotateY(0.2f));

		var b = new EmbeddedEnvironment(null, ORIGIN, a);
		b.transforms(new Matrix4f().translate(0, 0, 3), new Matrix3f().rotateZ(0.3f));

		var c = new EmbeddedEnvironment(null, ORIGIN, b);
		c.transforms(new Matrix4f().scale(2, 2, 2), new Matrix3f().rotateX(0.4f));

		// Manual composition: root * a * b * c at each level for both matrices.
		Matrix4f expectedPose = new Matrix4f()
				.translate(1, 0, 0)
				.translate(0, 2, 0)
				.translate(0, 0, 3)
				.scale(2, 2, 2);
		Matrix3f expectedNormal = new Matrix3f()
				.rotateX(0.1f)
				.rotateY(0.2f)
				.rotateZ(0.3f)
				.rotateX(0.4f);

		Matrix4f actualPose = new Matrix4f();
		Matrix3f actualNormal = new Matrix3f();
		c.composeMatrices(actualPose, actualNormal);

		Assertions.assertEquals(expectedPose, actualPose,
				"4-level deep tree should compose to the expected pose product");
		Assertions.assertEquals(expectedNormal, actualNormal,
				"4-level deep tree should compose to the expected normal product");
	}

	@Test
	void siblingsAreIndependent() {
		var root = new EmbeddedEnvironment(null, ORIGIN);
		var a = new EmbeddedEnvironment(null, ORIGIN, root);
		var b = new EmbeddedEnvironment(null, ORIGIN, root);

		a.delete();
		Assertions.assertFalse(root.children().contains(a));
		Assertions.assertTrue(root.children().contains(b),
				"deleting a sibling must not affect the other");
	}

}
