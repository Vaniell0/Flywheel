package dev.engine_room.flywheel.backend.engine;

import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

import org.jetbrains.annotations.UnknownNullability;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;

public class InstanceHandleImpl<I extends Instance> implements InstanceHandle {
	@SuppressWarnings("rawtypes")
	private static final AtomicReferenceFieldUpdater<InstanceHandleImpl, State> STATE_UPDATER =
			AtomicReferenceFieldUpdater.newUpdater(InstanceHandleImpl.class, State.class, "state");

	@UnknownNullability
	public volatile State<I> state;
	public int index;

	public InstanceHandleImpl(@UnknownNullability State<I> state) {
		this.state = state;
	}

	/**
	 * Atomically swap the state from {@code expected} to {@code updated}. Returns true on win,
	 * false if another writer changed the state first. Used by stealInstance, BaseInstancer.clear,
	 * and the page paths to claim ownership transitions without conflicting writers tearing
	 * the field.
	 */
	public boolean compareAndSetState(State<I> expected, State<I> updated) {
		return STATE_UPDATER.compareAndSet(this, expected, updated);
	}

	@Override
	public void setChanged() {
		// setChanged side effects are idempotent (a bit set on an AtomicBitSet) and the
		// state itself does not transition — every State.setChanged returns `this`. Safe
		// to read once and run without CAS.
		state.setChanged(index);
	}

	@Override
	public void setDeleted() {
		while (true) {
			State<I> current = state;
			if (current instanceof Deleted) {
				clear();
				return;
			}
			if (current instanceof Hidden) {
				// Hidden swallows setDeleted (returns itself). Match the original
				// semantics: keep the state, still null out our index.
				clear();
				return;
			}
			if (current instanceof Stealing) {
				// A stealer is mid-move. Wait for it to commit a final state, then retry.
				Thread.yield();
				continue;
			}
			// BaseInstancer or InstancePage: transition to Deleted with a side effect
			// (notifyRemoval / page clear). Run the side effect once on the CAS winner.
			if (compareAndSetState(current, Deleted.instance())) {
				current.setDeleted(index);
				clear();
				return;
			}
		}
	}

	@Override
	public void setVisible(boolean visible) {
		// setVisible has the messiest dispatch: Hidden → reveal (allocates a list slot
		// in the new instancer), BaseInstancer/InstancePage → Hidden (reads instances
		// list under lock). Both side effects are not safely reorderable around a CAS
		// retry. Use the handle as a monitor for this one path; the other state writes
		// in this class still go through CAS.
		synchronized (this) {
			state = state.setVisible(this, index, visible);
		}
	}

	@Override
	public boolean isVisible() {
		return state instanceof AbstractInstancer<?>;
	}

	public void clear() {
		index = -1;
	}

	public interface State<I extends Instance> {
		State<I> setChanged(int index);

		State<I> setDeleted(int index);

		State<I> setVisible(InstanceHandleImpl<I> handle, int index, boolean visible);
	}

	public record Hidden<I extends Instance>(AbstractInstancer.Recreate<I> recreate, I instance) implements State<I> {
		@Override
		public State<I> setChanged(int index) {
			return this;
		}

		@Override
		public State<I> setDeleted(int index) {
			return this;
		}

		@Override
		public State<I> setVisible(InstanceHandleImpl<I> handle, int index, boolean visible) {
			if (!visible) {
				return this;
			}
			var instancer = recreate.recreate();
			return instancer.revealInstance(handle, instance);
		}
	}

	public record Deleted<I extends Instance>() implements State<I> {
		private static final Deleted<?> INSTANCE = new Deleted<>();

		@SuppressWarnings("unchecked")
		public static <I extends Instance> Deleted<I> instance() {
			return (Deleted<I>) INSTANCE;
		}

		@Override
		public State<I> setChanged(int index) {
			return this;
		}

		@Override
		public State<I> setDeleted(int index) {
			return this;
		}

		@Override
		public State<I> setVisible(InstanceHandleImpl<I> handle, int index, boolean visible) {
			return this;
		}
	}

	/**
	 * A short-lived sentinel state held by stealInstance while it is mid-move: ownership
	 * has been claimed via CAS but the new instancer's list slot has not yet been
	 * populated. Other writers seeing this state must back off (retry) rather than
	 * commit transitions against half-moved data. The mover replaces this sentinel with
	 * the final state after addLocked / addInner returns.
	 */
	public record Stealing<I extends Instance>() implements State<I> {
		private static final Stealing<?> INSTANCE = new Stealing<>();

		@SuppressWarnings("unchecked")
		public static <I extends Instance> Stealing<I> instance() {
			return (Stealing<I>) INSTANCE;
		}

		@Override
		public State<I> setChanged(int index) {
			return this;
		}

		@Override
		public State<I> setDeleted(int index) {
			return this;
		}

		@Override
		public State<I> setVisible(InstanceHandleImpl<I> handle, int index, boolean visible) {
			return this;
		}
	}
}
