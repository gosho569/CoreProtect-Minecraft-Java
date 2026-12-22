package net.coreprotect.command.ui;

import java.util.ArrayDeque;
import java.util.Deque;

public final class UiContext {
    private static final ThreadLocal<Deque<UiFlag>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    private UiContext() {
    }

    public static UiFlag current() {
        Deque<UiFlag> deque = STACK.get();
        UiFlag top = deque.peek();
        return top != null ? top : UiFlag.DEFAULT;
    }

    public static UiContext.Scope push(UiFlag flag) {
        UiFlag resolved = flag == null ? UiFlag.DEFAULT : flag;
        Deque<UiFlag> deque = STACK.get();
        deque.push(resolved);
        return new UiContext.Scope(deque);
    }

    public static final class Scope implements AutoCloseable {
        private final Deque<UiFlag> deque;
        private boolean closed;

        private Scope(Deque<UiFlag> deque) {
            this.deque = deque;
        }

        @Override
        public void close() {
            if (!this.closed) {
                this.closed = true;
                if (!this.deque.isEmpty()) {
                    this.deque.pop();
                }

                if (this.deque.isEmpty()) {
                    UiContext.STACK.remove();
                }
            }
        }
    }
}
