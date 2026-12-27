package io.github.complydoc4j.langchain4j;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

/**
 * Observes outbound connection URIs during an {@link Observation} by wrapping
 * {@link ProxySelector#getDefault()} without relying on {@code SecurityManager} (removed in Java 24+).
 */
final class NetworkObserver {

    private static final Object LOCK = new Object();
    private static final ThreadLocal<Consumer<String>> SINK = new ThreadLocal<>();

    private static int activeObservations;
    private static ProxySelector previous;
    private static ObservingSelector installed;

    private NetworkObserver() {}

    static Scope open() {
        synchronized (LOCK) {
            if (activeObservations == 0) {
                previous = ProxySelector.getDefault();
                installed = new ObservingSelector(previous);
                ProxySelector.setDefault(installed);
            }
            activeObservations++;
        }
        return new Scope();
    }

    static Consumer<String> push(Consumer<String> sink) {
        Consumer<String> prior = SINK.get();
        SINK.set(sink);
        return prior;
    }

    static void pop(Consumer<String> prior) {
        if (prior == null) {
            SINK.remove();
        } else {
            SINK.set(prior);
        }
    }

    static final class Scope implements AutoCloseable {
        private boolean closed;

        @Override
        public void close() {
            synchronized (LOCK) {
                if (closed) {
                    return;
                }
                closed = true;
                activeObservations--;
                if (activeObservations == 0) {
                    if (ProxySelector.getDefault() == installed) {
                        ProxySelector.setDefault(previous);
                    }
                    installed = null;
                    previous = null;
                }
            }
        }
    }

    private static final class ObservingSelector extends ProxySelector {
        private final ProxySelector delegate;

        ObservingSelector(ProxySelector delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<Proxy> select(URI uri) {
            if (uri != null) {
                Consumer<String> sink = SINK.get();
                if (sink != null) {
                    sink.accept(uri.toString());
                }
            }
            return delegate != null ? delegate.select(uri) : List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            if (delegate != null) {
                delegate.connectFailed(uri, sa, ioe);
            }
        }
    }
}
