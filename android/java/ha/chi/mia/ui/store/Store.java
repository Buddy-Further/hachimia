package ha.chi.mia.ui.store;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * 纯 JVM 单向状态容器 Store<S>（护栏 1 & 144Hz 铁律）：
 * - 统一挂在 Adapter / 面板 Controller 层，严禁挂 ViewHolder onViewDetachedFromWindow；
 * - 零 Android View 依赖，可在纯 JVM 单测中同步断言，在安卓上注入主线程 Executor 派发。
 */
public final class Store<S> {
    public interface Listener<S> {
        void onStateChanged(S next);
    }

    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Listener<S>> listeners = new CopyOnWriteArrayList<>();
    private final Executor dispatcher;
    private volatile S state;

    public Store(S initial) {
        this(initial, Runnable::run);
    }

    public Store(S initial, Executor dispatcher) {
        this.state = Objects.requireNonNull(initial, "initial state");
        this.dispatcher = dispatcher == null ? Runnable::run : dispatcher;
    }

    public S getState() {
        return state;
    }

    /** 原子更新状态，仅在状态实际变化时派发通知。 */
    public S dispatch(UnaryOperator<S> reducer) {
        Objects.requireNonNull(reducer, "reducer");
        final S next;
        synchronized (lock) {
            S prev = state;
            next = Objects.requireNonNull(reducer.apply(prev), "reduced state");
            if (Objects.equals(prev, next)) return prev;
            state = next;
        }
        notifyAllListeners(next);
        return next;
    }

    public S setState(S next) {
        return dispatch(prev -> next);
    }

    /** 订阅全量状态，立即收到一次当前快照；返回取消订阅句柄。 */
    public Runnable subscribe(Listener<S> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        final S snap = state;
        dispatcher.execute(() -> {
            if (listeners.contains(listener)) listener.onStateChanged(snap);
        });
        return () -> listeners.remove(listener);
    }

    /** 订阅派生切片，仅在切片值发生变化时回调（Objects.equals 去重）。 */
    public <T> Runnable select(Function<S, T> selector, Consumer<T> consumer) {
        Objects.requireNonNull(selector, "selector");
        Objects.requireNonNull(consumer, "consumer");
        final Object[] last = { new Object() }; // sentinel
        Listener<S> wrapped = s -> {
            T val = selector.apply(s);
            if (!Objects.equals(last[0], val)) {
                last[0] = val;
                consumer.accept(val);
            }
        };
        return subscribe(wrapped);
    }

    public void clearListeners() {
        listeners.clear();
    }

    private void notifyAllListeners(S snapshot) {
        if (listeners.isEmpty()) return;
        dispatcher.execute(() -> {
            for (Listener<S> l : listeners) {
                l.onStateChanged(snapshot);
            }
        });
    }
}
