package dev.engine_room.flywheel.backend.engine;

import org.jetbrains.annotations.UnknownNullability;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;

public class InstanceHandleImpl<I extends Instance> implements InstanceHandle {
	@UnknownNullability
	public State<I> state;
	public int index;

	public InstanceHandleImpl(@UnknownNullability State<I> state) {
		this.state = state;
	}

	// All state-mutating paths (setChanged/setDeleted/setVisible/stealInstance/page.add/
	// page.takeFrom/instancer.clear) synchronize on this handle so the read of
	// `state` and the write of the next state form an atomic transition. Without
	// this, two writers reading the same state in parallel could each commit a
	// different next state and leave the handle in an inconsistent place
	// (instance listed in two pages, or state pointing to one owner while
	// another's list still has the entry). Locking on the handle itself is the
	// minimum scope that covers all of those paths uniformly.
	@Override
	public void setChanged() {
		synchronized (this) {
			state = state.setChanged(index);
		}
	}

	@Override
	public void setDeleted() {
		synchronized (this) {
			state = state.setDeleted(index);
		}
		// invalidate ourselves
		clear();
	}

	@Override
	public void setVisible(boolean visible) {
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
}
