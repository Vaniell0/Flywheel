package dev.engine_room.flywheel.backend.engine;

import java.util.ArrayList;

import org.jetbrains.annotations.Nullable;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.backend.util.AtomicBitSet;

public abstract class BaseInstancer<I extends Instance> extends AbstractInstancer<I> implements InstanceHandleImpl.State<I> {
	// Lock for all instances, only needs to be used in methods that may run on the TaskExecutor.
	protected final Object lock = new Object();
	protected final ArrayList<I> instances = new ArrayList<>();
	protected final ArrayList<InstanceHandleImpl<I>> handles = new ArrayList<>();

	protected final AtomicBitSet changed = new AtomicBitSet();
	protected final AtomicBitSet deleted = new AtomicBitSet();

	protected BaseInstancer(InstancerKey<I> key, Recreate<I> recreate) {
		super(key, recreate);
	}


	@Override
	public InstanceHandleImpl.State<I> setChanged(int index) {
		notifyDirty(index);
		return this;
	}

	@Override
	public InstanceHandleImpl.State<I> setDeleted(int index) {
		notifyRemoval(index);
		return InstanceHandleImpl.Deleted.instance();
	}

	@Override
	public InstanceHandleImpl.State<I> setVisible(InstanceHandleImpl<I> handle, int index, boolean visible) {
		if (visible) {
			return this;
		}

		notifyRemoval(index);

		I instance;
		synchronized (lock) {
			// I think we need to lock to prevent wacky stuff from happening if the array gets resized.
			instance = instances.get(index);
		}

		return new InstanceHandleImpl.Hidden<>(recreate, instance);
	}

	@Override
	public I createInstance() {
		var handle = new InstanceHandleImpl<>(this);
		I instance = type.create(handle);

		synchronized (lock) {
			handle.index = instances.size();
			addLocked(instance, handle);
			return instance;
		}
	}

	public InstanceHandleImpl.State<I> revealInstance(InstanceHandleImpl<I> handle, I instance) {
		synchronized (lock) {
			handle.index = instances.size();
			addLocked(instance, handle);
		}
		return this;
	}

	@Override
	public void stealInstance(@Nullable I instance) {
		if (instance == null) {
			return;
		}

		var instanceHandle = instance.handle();

		if (!(instanceHandle instanceof InstanceHandleImpl<?>)) {
			// UB: do nothing
			return;
		}

		// Should InstanceType have an isInstance method?
		@SuppressWarnings("unchecked") var handle = (InstanceHandleImpl<I>) instanceHandle;

		// Two-phase CAS: first claim the handle by transitioning to a Stealing sentinel,
		// then perform the move and replace the sentinel with the final owner. Other
		// writers (clear, setDeleted, another stealer) bail or retry while the
		// sentinel is in place, which gives us an exclusive window to mutate handle.index
		// and the new instancer's list without any monitor.
		while (true) {
			var current = handle.state;

			if (current == this) {
				return;
			}
			if (current instanceof InstanceHandleImpl.Deleted) {
				return;
			}
			if (current instanceof InstanceHandleImpl.Hidden<I> hidden && recreate.equals(hidden.recreate())) {
				return;
			}
			if (current instanceof InstanceHandleImpl.Stealing) {
				// Another mover holds the claim. Yield and retry from the fresh state.
				Thread.yield();
				continue;
			}

			if (current instanceof BaseInstancer<I> other) {
				if (!handle.compareAndSetState(current, InstanceHandleImpl.Stealing.instance())) {
					continue;
				}

				// We hold the sentinel — exclusive ownership of the move.
				int oldIndex = handle.index;
				other.notifyRemoval(oldIndex);

				synchronized (lock) {
					handle.index = instances.size();
					addLocked(instance, handle);
				}

				// Replace sentinel with the final owner. Always succeeds because no
				// other writer can transition out of Stealing.
				handle.compareAndSetState(InstanceHandleImpl.Stealing.instance(), this);
				return;
			}

			if (current instanceof InstanceHandleImpl.Hidden<I>) {
				var next = new InstanceHandleImpl.Hidden<>(recreate, instance);
				if (!handle.compareAndSetState(current, next)) {
					continue;
				}
				return;
			}

			// Unknown state class — leave the handle alone rather than corrupt it.
			return;
		}
	}

	/**
	 * Calls must be synchronized on {@link #lock}.
	 */
	private void addLocked(I instance, InstanceHandleImpl<I> handle) {
		instances.add(instance);
		handles.add(handle);
		setIndexChanged(handle.index);
	}

	public int instanceCount() {
		return instances.size();
	}

	public void notifyDirty(int index) {
		if (index < 0 || index >= instanceCount()) {
			return;
		}
		setIndexChanged(index);
	}

	protected void setIndexChanged(int index) {
		changed.set(index);
	}

	public void notifyRemoval(int index) {
		if (index < 0 || index >= instanceCount()) {
			return;
		}
		deleted.set(index);
	}

	/**
	 * Clear all instances without freeing resources.
	 */
	public void clear() {
		for (InstanceHandleImpl<I> handle : handles) {
			// Only clear handles that still belong to this instancer at the moment of
			// the CAS. If a stealer just moved them out, leave them alone — the new
			// owner is responsible. The CAS this→Deleted prevents racing with a
			// concurrent stealer reading state==this and writing state=stealer.
			if (handle.compareAndSetState(this, InstanceHandleImpl.Deleted.instance())) {
				handle.clear();
			}
		}
		instances.clear();
		handles.clear();
		changed.clear();
		deleted.clear();
	}
}
