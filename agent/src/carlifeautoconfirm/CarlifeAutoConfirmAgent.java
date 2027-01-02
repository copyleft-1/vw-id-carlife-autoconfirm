package carlifeautoconfirm;

import de.vw.mib.desktop.DesktopManager;
import de.vw.mib.event.dispatcher.FrameworkEventDispatcher;
import de.vw.mib.timer.Invoker;
import de.vw.mib.widgets.View;
import de.vw.mib.widgets.event.PropertyChangedListener;
import de.vw.mib.widgets.event.ScreenAreaStateListener;
import de.vw.mib.widgets.event.ViewChangedListener;
import de.vw.mib.widgets.internal.ServiceManager;
import de.vw.mib.widgets.models.ContainerModel;
import de.vw.mib.widgets.models.ScreenAreaModel;
import de.vw.mib.widgets.models.WidgetModel;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/**
 * Standalone, event-driven auto-confirm for the CarLife connection popup.
 * Only watches PO_PHONE_CONNECTION_MANAGER_CONFIRM_AC_DATATRANSFER and its
 * Button_Connect; never touches Button_Cancel or any other popup.
 *
 * Attach options: operation\nreplyPath\njarPath
 */
public final class CarlifeAutoConfirmAgent {
    private static final String PROP_RUNTIME = "carlife.autoconfirm.runtime";
    private static final String LOG_PROP = "carlife.autoconfirm.log";
    private static final String DEFAULT_LOG = "/tmp/carlife-autoconfirm.log";
    private static final String POPUP_NAME = "PO_PHONE_CONNECTION_MANAGER_CONFIRM_AC_DATATRANSFER";
    private static final String LOW_PRIO_NAME = "ScreenAreaLowPrioPopups";
    private static final String CONNECT_NAME = "Button_Connect";

    private CarlifeAutoConfirmAgent() {
    }

    public static void agentmain(final String options) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                String result;
                try {
                    String[] parts = options.split("\n", -1);
                    if (parts.length != 3) throw new IllegalArgumentException("Missing agent request");
                    result = execute(parts[0], parts[2]);
                } catch (Throwable error) {
                    result = "ERROR " + error.getClass().getSimpleName() + " "
                            + String.valueOf(error.getMessage()).replace('\n', ' ');
                    log("attach failed: " + stack(error));
                }
                try {
                    String[] parts = options.split("\n", -1);
                    if (parts.length == 3) writeReply(Paths.get(parts[1]), result);
                } catch (Exception error) {
                    log("reply failed: " + error);
                }
            }
        }, "CarlifeAutoConfirmAttach");
        thread.setDaemon(true);
        thread.start();
    }

    private static Runtime createWhenReady(long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        Exception last = null;
        boolean waitingLogged = false;
        while (true) {
            try {
                return Runtime.create();
            } catch (IllegalStateException error) {
                String message = String.valueOf(error.getMessage());
                if (!message.contains("HMI bundle context unavailable")
                        && !message.contains("HMI services unavailable")) {
                    throw error;
                }
                last = error;
                if (!waitingLogged) {
                    log("waiting for HMI bundle context");
                    waitingLogged = true;
                }
            }
            if (System.currentTimeMillis() >= deadline) throw last;
            try {
                Thread.sleep(100L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw last;
            }
        }
    }

    private static String execute(String op, String jar) throws Exception {
        if ("install".equals(op) || "reload".equals(op)) {
            stopExisting();
            Runtime runtime = createWhenReady(35000L);
            System.getProperties().put(PROP_RUNTIME, runtime);
            String state = runtime.start();
            log("installed " + op + " jar=" + jar);
            return "AUTOCONFIRM_READY " + state;
        }
        if ("status".equals(op)) {
            Object runtime = System.getProperties().get(PROP_RUNTIME);
            return "AUTOCONFIRM_STATUS active=" + (runtime != null);
        }
        if ("remove".equals(op) || "cleanup".equals(op)) {
            stopExisting();
            log("removed");
            return "AUTOCONFIRM_REMOVED";
        }
        throw new IllegalArgumentException("Unknown operation " + op);
    }

    private static void stopExisting() {
        Object old = System.getProperties().remove(PROP_RUNTIME);
        if (old == null) return;
        try {
            old.getClass().getMethod("stop").invoke(old);
        } catch (Throwable error) {
            log("old runtime stop error: " + error);
        }
    }

    static void writeReply(Path reply, String text) throws Exception {
        Path tmp = reply.resolveSibling(reply.getFileName().toString() + ".pending");
        Files.write(tmp, (text + "\n").getBytes(StandardCharsets.UTF_8));
        Files.move(tmp, reply, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static void log(String line) {
        synchronized (CarlifeAutoConfirmAgent.class) {
            try {
                String name = System.getProperty(LOG_PROP, DEFAULT_LOG);
                Path file = Paths.get(name);
                try {
                    if (Files.exists(file) && Files.size(file) >= 262144L) {
                        Files.move(file, file.resolveSibling(file.getFileName().toString() + ".1"),
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Throwable ignored) {
                }
                String stamped = "[" + (System.currentTimeMillis() / 1000L) + "] " + line + "\n";
                Files.write(file, stamped.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
            } catch (Throwable ignored) {
            }
        }
    }

    static String stack(Throwable error) {
        StringWriter out = new StringWriter();
        error.printStackTrace(new PrintWriter(out));
        return out.toString().replace('\n', ' ');
    }

    public static final class Runtime {
        private final BundleContext context;
        private final ServiceReference dispatchRef;
        private final ServiceReference desktopRef;
        private final Invoker ui;
        private final DesktopManager desktop;
        private final IdentityHashMap<WidgetModel, Boolean> watched =
                new IdentityHashMap<WidgetModel, Boolean>();
        private final IdentityHashMap<View, Boolean> watchedViews =
                new IdentityHashMap<View, Boolean>();
        private View lowView;
        private final PropertyChangedListener listener = new PropertyChangedListener() {
            @Override
            public void propertyChanged(WidgetModel widget, int property) {
                needRescan = true;
                scheduleCheck();
            }
        };
        private final ScreenAreaStateListener areaListener = new ScreenAreaStateListener() {
            @Override
            public void screenAreaStateChanged(ScreenAreaModel area, String name, int state) {
                String n = name == null ? "" : name;
                if (n.contains("AppConnect") || n.contains("LowPrio") || n.contains("Stage")) {
                    needRescan = true;
                }
                scheduleCheck();
            }
        };
        private final ViewChangedListener viewListener = new ViewChangedListener() {
            @Override public void viewCovered() { needRescan = true; scheduleCheck(); }
            @Override public void viewUncovered() { needRescan = true; scheduleCheck(); }
            @Override public void viewInited(View view) { needRescan = true; scheduleCheck(); }
            @Override public void viewEntered(View view) { needRescan = true; scheduleCheck(); }
            @Override public void viewLeaving(View view) { needRescan = true; scheduleCheck(); }
            @Override public void viewLeft(View view) { needRescan = true; scheduleCheck(); }
            @Override public void viewChanged(View view) { needRescan = true; scheduleCheck(); }
        };
        private View rootView;
        private volatile boolean needRescan = true;
        private final AtomicBoolean queued = new AtomicBoolean(false);
        private volatile WidgetModel popup;
        private volatile WidgetModel connect;
        private WidgetModel clickedPopup;
        private volatile boolean stopped;
        private volatile long lastClickAt;

        private Runtime(BundleContext context, ServiceReference dispatchRef, ServiceReference desktopRef,
                        Invoker ui, DesktopManager desktop) {
            this.context = context;
            this.dispatchRef = dispatchRef;
            this.desktopRef = desktopRef;
            this.ui = ui;
            this.desktop = desktop;
        }

        static Runtime create() throws Exception {
            BundleContext context = ServiceManager.bundleContext;
            if (context == null) throw new IllegalStateException("HMI bundle context unavailable");
            ServiceReference dispatchRef = null;
            ServiceReference desktopRef = null;
            try {
                dispatchRef = context.getServiceReference(FrameworkEventDispatcher.class.getName());
                desktopRef = context.getServiceReference(DesktopManager.class.getName());
                if (dispatchRef == null || desktopRef == null) {
                    throw new IllegalStateException("HMI services unavailable");
                }
                Object invoker = context.getService(dispatchRef);
                Object manager = context.getService(desktopRef);
                if (!(invoker instanceof Invoker) || !(manager instanceof DesktopManager)) {
                    throw new IllegalStateException("Unexpected HMI service types");
                }
                return new Runtime(context, dispatchRef, desktopRef, (Invoker) invoker, (DesktopManager) manager);
            } catch (Exception | Error failure) {
                if (desktopRef != null) {
                    try { context.ungetService(desktopRef); } catch (RuntimeException ignored) {}
                }
                if (dispatchRef != null) {
                    try { context.ungetService(dispatchRef); } catch (RuntimeException ignored) {}
                }
                throw failure;
            }
        }

        private volatile boolean screenReady;
        private volatile boolean screenAttached;
        private volatile WidgetModel lowPrioRoot;
        private boolean fallbackStarted;

        private boolean attachScreen() {
            Object screen = call(desktop, "getScreen");
            if (!(screen instanceof WidgetModel)) return false;
            WidgetModel s = (WidgetModel) screen;
            if (rootView == null || rootView != s) {
                watch(s);
                if (s instanceof View) {
                    if (rootView != null) {
                        try { rootView.removeScreenAreaStateListener(areaListener); } catch (Throwable ignored) {}
                        try { rootView.removeViewChangedListener(viewListener); } catch (Throwable ignored) {}
                    }
                    rootView = (View) s;
                    rootView.addScreenAreaStateListener(areaListener);
                    rootView.addViewChangedListener(viewListener);
                }
                if (!screenAttached) {
                    screenAttached = true;
                    log("screen attached name=" + str(call(s, "get_name")) + " view=" + (s instanceof View));
                }
            }
            WidgetModel appConnect = findByName(s, "APPCONNECTDESKTOP_MAIN");
            WidgetModel lowPrio = findByName(s, "ScreenAreaLowPrioPopups");
            if (lowPrio != null) lowPrioRoot = lowPrio;
            if (appConnect instanceof View) watchView((View) appConnect);
            if (lowPrio instanceof View) watchView((View) lowPrio);
            rescan(s);
            if (!screenReady && (lowPrio != null || appConnect != null)) {
                screenReady = true;
                log("screen ready name=" + str(call(s, "get_name")) + " appConnect=" + (appConnect != null) + " lowPrio=" + (lowPrio != null));
            }
            return screenReady;
        }

        String start() throws Exception {
            final CountDownLatch latch = new CountDownLatch(1);
            final boolean[] immediate = new boolean[1];
            ui.invoke(new Runnable() {
                @Override
                public void run() {
                    try {
                        immediate[0] = attachScreen();
                        if (immediate[0] && popup != null && connect != null) check();
                    } catch (Throwable error) {
                        log("start error " + error);
                    } finally {
                        latch.countDown();
                    }
                }
            });
            latch.await(4L, TimeUnit.SECONDS);
            startFallback();
            if (screenReady) {
                log("armed event-driven popup=" + (popup != null) + " connect=" + (connect != null));
                return "armed popup=" + (popup != null) + " connect=" + (connect != null);
            }
            log("screen not ready yet; waiting for UI init");
            Thread wait = new Thread(new Runnable() {
                @Override
                public void run() {
                    long deadline = System.currentTimeMillis() + 45000L;
                    while (!stopped && !screenReady && System.currentTimeMillis() < deadline) {
                        try {
                            Thread.sleep(500L);
                        } catch (InterruptedException e) {
                            return;
                        }
                        try {
                            ui.invoke(new Runnable() {
                                @Override
                                public void run() {
                                    if (stopped) return;
                                    try {
                                        if (attachScreen() && popup != null && connect != null) check();
                                    } catch (Throwable error) {
                                        log("screen wait error " + error);
                                    }
                                }
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!stopped) {
                        if (screenReady) {
                            log("armed event-driven popup=" + (popup != null) + " connect=" + (connect != null));
                        } else {
                            log("screen wait timeout; root listeners still active");
                        }
                    }
                }
            }, "CarlifeAutoConfirmScreenWait");
            wait.setDaemon(true);
            wait.start();
            return "armed popup=false connect=false waiting=screen";
        }

        private void startFallback() {
            synchronized (this) {
                if (fallbackStarted || stopped) return;
                fallbackStarted = true;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (!stopped) {
                        try {
                            Thread.sleep(500L);
                        } catch (InterruptedException e) {
                            return;
                        }
                        try {
                            ui.invoke(new Runnable() {
                                @Override
                                public void run() {
                                    if (stopped) return;
                                    try {
                                        if ((popup == null || connect == null) && lowPrioRoot != null) {
                                            WidgetModel p = findByName(lowPrioRoot, POPUP_NAME);
                                            if (p != null) {
                                                WidgetModel b = findByName(p, CONNECT_NAME);
                                                if (b != null) {
                                                    watch(p);
                                                    watch(b);
                                                    if (p instanceof View) watchView((View) p);
                                                    if (p != popup) clickedPopup = null;
                                                    popup = p;
                                                    connect = b;
                                                }
                                            }
                                        }
                                        check();
                                    } catch (Throwable error) {
                                        log("fallback error " + error);
                                    }
                                }
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "CarlifeAutoConfirmLowPrioFallback");
            t.setDaemon(true);
            t.start();
        }

        private void watch(WidgetModel w) {
            if (w == null || stopped) return;
            synchronized (watched) {
                if (watched.containsKey(w)) return;
                watched.put(w, Boolean.TRUE);
            }
            try {
                w.addPropertyChangedListener(listener);
            } catch (Throwable t) {
                synchronized (watched) { watched.remove(w); }
            }
        }

        private void watchView(View v) {
            if (v == null || stopped) return;
            synchronized (watchedViews) {
                if (watchedViews.containsKey(v)) return;
                watchedViews.put(v, Boolean.TRUE);
            }
            try { v.addViewChangedListener(viewListener); } catch (Throwable ignored) {}
            try { v.addScreenAreaStateListener(areaListener); } catch (Throwable ignored) {}
        }

        private void unwatchAll() {
            IdentityHashMap<WidgetModel, Boolean> copy;
            synchronized (watched) {
                copy = new IdentityHashMap<WidgetModel, Boolean>(watched);
                watched.clear();
            }
            for (WidgetModel w : copy.keySet()) {
                try { w.removePropertyChangedListener(listener); } catch (Throwable ignored) {}
            }
            IdentityHashMap<View, Boolean> viewCopy;
            synchronized (watchedViews) {
                viewCopy = new IdentityHashMap<View, Boolean>(watchedViews);
                watchedViews.clear();
            }
            for (View v : viewCopy.keySet()) {
                try { v.removeViewChangedListener(viewListener); } catch (Throwable ignored) {}
                try { v.removeScreenAreaStateListener(areaListener); } catch (Throwable ignored) {}
            }
            lowView = null;
        }

        private boolean rescan(Object screen) {
            WidgetModel low = null;
            WidgetModel p = null;
            WidgetModel b = null;
            if (screen instanceof WidgetModel) {
                ArrayDeque<Object> q = new ArrayDeque<Object>();
                IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>();
                q.add(screen);
                int guard = 0;
                while (!q.isEmpty() && guard++ < 20000) {
                    Object n = q.poll();
                    if (n == null || seen.put(n, Boolean.TRUE) != null) continue;
                    String nm = str(call(n, "get_name"));
                    if (LOW_PRIO_NAME.equals(nm)) low = (WidgetModel) n;
                    if (POPUP_NAME.equals(nm)) p = (WidgetModel) n;
                    if (p != null && CONNECT_NAME.equals(nm) && isDescendantOf(n, p)) {
                        b = (WidgetModel) n;
                    }
                    if (n instanceof ContainerModel) {
                        WidgetModel[] kids = ((ContainerModel) n).getChildren();
                        if (kids != null) for (WidgetModel k : kids) q.add(k);
                    }
                }
            }
            if (low != null) {
                watch(low);
                lowPrioRoot = low;
            }
            if (p != null) {
                watch(p);
                if (p instanceof View) watchView((View) p);
            }
            if (b != null) watch(b);
            // APP Connect is the only screen where the CarLife confirmation
            // popup is created; watch its lifecycle to rescan on entry.
            WidgetModel appConnect = findByName(screen, "APPCONNECTDESKTOP_MAIN");
            if (appConnect != null) {
                watch(appConnect);
                if (appConnect instanceof View) watchView((View) appConnect);
            }
            if (p != this.popup) clickedPopup = null;
            this.popup = p;
            this.connect = b;
            return p != null && b != null;
        }

        private WidgetModel findByName(Object screen, String name) {
            if (!(screen instanceof WidgetModel)) return null;
            ArrayDeque<Object> q = new ArrayDeque<Object>();
            q.add(screen);
            int guard = 0;
            while (!q.isEmpty() && guard++ < 20000) {
                Object n = q.poll();
                if (n == null) continue;
                if (name.equals(str(call(n, "get_name")))) return (WidgetModel) n;
                if (n instanceof ContainerModel) {
                    WidgetModel[] kids = ((ContainerModel) n).getChildren();
                    if (kids != null) for (WidgetModel k : kids) q.add(k);
                }
            }
            return null;
        }

        private boolean isDescendantOf(Object node, Object ancestor) {
            if (node == null || ancestor == null) return false;
            if (node == ancestor) return true;
            Object cur = node;
            int guard = 0;
            while (cur != null && guard++ < 100) {
                cur = call(cur, "getParent");
                if (cur == ancestor) return true;
            }
            return false;
        }

        private void scheduleCheck() {
            if (stopped || !queued.compareAndSet(false, true)) return;
            try {
                ui.invoke(new Runnable() {
                    @Override
                    public void run() {
                        queued.set(false);
                        check();
                    }
                });
            } catch (Throwable t) {
                queued.set(false);
            }
        }

        private void check() {
            if (stopped) return;
            try {
                if (needRescan || popup == null || connect == null) {
                    needRescan = false;
                    Object screen = call(desktop, "getScreen");
                    if (screen instanceof WidgetModel) rescan(screen);
                }
                WidgetModel p = popup;
                WidgetModel b = connect;
                if (p == null || b == null) return;
                boolean pv = Boolean.TRUE.equals(call(p, "is_visible"))
                        && Boolean.TRUE.equals(call(p, "areParentsVisible"));
                if (!pv) {
                    if (p == clickedPopup) clickedPopup = null;
                    return;
                }
                if (!Boolean.TRUE.equals(call(b, "is_visible"))) return;
                if (!Boolean.TRUE.equals(call(b, "is_enabled"))) return;
                if (!Boolean.TRUE.equals(call(b, "areParentsVisible"))) return;
                long now = System.currentTimeMillis();
                if (now - lastClickAt < 2000L) return;
                lastClickAt = now;
                Object controller = call(b, "getController");
                if (controller == null) {
                    log("no_controller");
                    return;
                }
                call(controller, "fire_press");
                call(controller, "fire_release");
                clickedPopup = p;
                log("connect clicked name=" + str(call(b, "get_name")));
            } catch (Throwable error) {
                log("check error " + error);
            }
        }

        public void stop() {
            stopped = true;
            final CountDownLatch latch = new CountDownLatch(1);
            try {
                ui.invoke(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (rootView != null) {
                                try { rootView.removeScreenAreaStateListener(areaListener); } catch (Throwable ignored) {}
                                try { rootView.removeViewChangedListener(viewListener); } catch (Throwable ignored) {}
                                rootView = null;
                            }
                            unwatchAll();
                        } catch (Throwable ignored) {}
                        latch.countDown();
                    }
                });
                latch.await(2L, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
            }
            popup = null;
            connect = null;
            release(desktopRef);
            release(dispatchRef);
        }

        private void release(ServiceReference reference) {
            if (context != null && reference != null) {
                try { context.ungetService(reference); } catch (RuntimeException ignored) {}
            }
        }
    }

    private static Object call(Object t, String m, Object... a) {
        if (t == null) return null;
        for (Method x : t.getClass().getMethods()) {
            if (!x.getName().equals(m) || x.getParameterTypes().length != a.length) continue;
            try { x.setAccessible(true); } catch (Throwable ignored) {}
            try { return x.invoke(t, a); } catch (Throwable ignored) {}
            return null;
        }
        return null;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
