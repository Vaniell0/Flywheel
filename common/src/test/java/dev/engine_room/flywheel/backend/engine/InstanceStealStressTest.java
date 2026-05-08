package dev.engine_room.flywheel.backend.engine;

import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.InstanceWriter;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.backend.engine.embed.GlobalEnvironment;

import net.minecraft.resources.ResourceLocation;

/**
 * Reproduces the FIXME race in {@link BaseInstancer#stealInstance} where two threads stealing the
 * same instance into different instancers can both succeed, leaving a phantom copy in one of the
 * instancer lists. The fix makes ownership transitions go through an atomic CAS on the handle's
 * state field; this test wedges two stealers into the same instant via a {@link CyclicBarrier} and
 * checks that exactly one instancer holds the instance at the end of every round.
 */
class InstanceStealStressTest {
	private static final int ITERATIONS = 20_000;

	@Test
	@Timeout(120)
	void concurrentStealsLeaveExactlyOneOwner() throws InterruptedException {
		AtomicInteger duplicateRounds = new AtomicInteger();

		// Two distinct recreates so neither stealer bails on the "Hidden under our recreate" guard.
		var keyA = makeKey(1);
		var keyB = makeKey(2);
		var keySrc = makeKey(0);

		for (int iter = 0; iter < ITERATIONS; iter++) {
			var src = new FakeInstancer(keySrc, new AbstractInstancer.Recreate<>(keySrc, null));
			var a = new FakeInstancer(keyA, new AbstractInstancer.Recreate<>(keyA, null));
			var b = new FakeInstancer(keyB, new AbstractInstancer.Recreate<>(keyB, null));

			FakeInstance instance = src.createInstance();

			CyclicBarrier barrier = new CyclicBarrier(3);

			Runnable runA = () -> {
				try { barrier.await(); } catch (InterruptedException | BrokenBarrierException ignored) {}
				a.stealInstance(instance);
			};
			Runnable runB = () -> {
				try { barrier.await(); } catch (InterruptedException | BrokenBarrierException ignored) {}
				b.stealInstance(instance);
			};

			Thread t1 = new Thread(runA);
			Thread t2 = new Thread(runB);
			t1.start();
			t2.start();
			try { barrier.await(); } catch (BrokenBarrierException ignored) {}
			t1.join();
			t2.join();

			// notifyRemoval flips a deleted bit, not list removal — compaction is the
			// job of parallelUpdate which is a no-op in the test fixture. The bug
			// signature is therefore "two stealers each have a live entry": a
			// list slot with the instance whose corresponding deleted bit is clear.
			// Sequential steals (the post-fix outcome) propagate the deleted bit to
			// the loser, so live count drops to 1.
			int liveStolen = countLiveOccurrences(a, instance) + countLiveOccurrences(b, instance);
			if (liveStolen > 1) {
				duplicateRounds.incrementAndGet();
			}
		}

		Assertions.assertEquals(0, duplicateRounds.get(),
				"Concurrent stealInstance left both stealers with live entries in "
						+ duplicateRounds.get() + "/" + ITERATIONS + " rounds");
	}

	private static InstancerKey<FakeInstance> makeKey(int bias) {
		return new InstancerKey<>(GlobalEnvironment.INSTANCE, FAKE_TYPE, FAKE_MODEL, bias);
	}

	private static int countLiveOccurrences(BaseInstancer<FakeInstance> instancer, FakeInstance target) {
		synchronized (instancer.lock) {
			int count = 0;
			for (int i = 0; i < instancer.instances.size(); i++) {
				if (instancer.instances.get(i) == target && !instancer.deleted.get(i)) {
					count++;
				}
			}
			return count;
		}
	}

	private static final class FakeInstance implements Instance {
		private final InstanceType<FakeInstance> type;
		private final InstanceHandle handle;

		FakeInstance(InstanceType<FakeInstance> type, InstanceHandle handle) {
			this.type = type;
			this.handle = handle;
		}

		@Override
		public InstanceType<?> type() {
			return type;
		}

		@Override
		public InstanceHandle handle() {
			return handle;
		}
	}

	private static final InstanceType<FakeInstance> FAKE_TYPE = new InstanceType<>() {
		@Override
		public FakeInstance create(InstanceHandle handle) {
			return new FakeInstance(this, handle);
		}

		@Override
		public Layout layout() {
			return null;
		}

		@Override
		public InstanceWriter<FakeInstance> writer() {
			return null;
		}

		@Override
		public ResourceLocation vertexShader() {
			return null;
		}

		@Override
		public ResourceLocation cullShader() {
			return null;
		}
	};

	private static final Model FAKE_MODEL = new Model() {
		@Override
		public List<ConfiguredMesh> meshes() {
			return List.of();
		}

		@Override
		public Vector4fc boundingSphere() {
			return new Vector4f();
		}
	};

	private static final class FakeInstancer extends BaseInstancer<FakeInstance> {
		FakeInstancer(InstancerKey<FakeInstance> key, Recreate<FakeInstance> recreate) {
			super(key, recreate);
		}

		@Override
		public void parallelUpdate() {
		}

		@Override
		public void delete() {
		}
	}
}
