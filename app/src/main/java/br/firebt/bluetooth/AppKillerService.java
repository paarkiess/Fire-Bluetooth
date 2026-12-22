package br.firebt.bluetooth;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Serviço de acessibilidade do Recentes.
 *
 * 1) Registra qual app foi para a frente (usado para ordenar a lista por recentes).
 * 2) Automatiza "Forçar a interrupção": abre as informações de cada app na fila,
 *    toca no item, confirma um diálogo se aparecer e volta.
 */
public class AppKillerService extends AccessibilityService {

    static final String PREFS = "seen";

    private static final int IDLE = 0;
    private static final int OPEN = 1;
    private static final int SETTLE = 2;
    private static final int GAP = 3;
    private static final int DIAG = 4;

    private static final String[] FORCE_LABELS = {
            "forçar a interrupção", "forçar interrupção", "forçar parada",
            "force stop", "forzar detención", "forzar parada", "forcer l'arrêt"
    };
    private static final String[] CONFIRM_LABELS = {"ok", "sim", "yes", "confirmar", "confirm"};

    private static AppKillerService instance;
    private static String pendingDump;
    private static String pendingReport;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private final List<String> failures = new ArrayList<>();

    private int mode = IDLE;
    private long modeSince;
    private String current;
    private int total;
    private int position;
    private int stopped;
    private int alreadyStopped;
    private int clickTries;
    private boolean confirmed;
    private String lastSeenPkg;

    // ---------------------------------------------------------------- API estática (usada pela tela)

    static boolean isEnabled() {
        return instance != null;
    }

    static boolean isBusy() {
        return instance != null && instance.mode != IDLE;
    }

    static boolean start(List<String> packages) {
        if (instance == null || instance.mode != IDLE || packages.isEmpty()) return false;
        instance.begin(packages);
        return true;
    }

    static boolean diagnose(String pkg) {
        if (instance == null || instance.mode != IDLE) return false;
        instance.beginDiag(pkg);
        return true;
    }

    static String takeDump() {
        String d = pendingDump;
        pendingDump = null;
        return d;
    }

    static String takeReport() {
        String r = pendingReport;
        pendingReport = null;
        return r;
    }

    // ---------------------------------------------------------------- ciclo de vida

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void shutdown() {
        handler.removeCallbacksAndMessages(null);
        mode = IDLE;
        queue.clear();
        if (instance == this) instance = null;
    }

    @Override
    public void onInterrupt() {
    }

    // ---------------------------------------------------------------- rastreio do app em primeiro plano

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence p = e.getPackageName();
        if (p == null) return;
        String pkg = p.toString();
        if (pkg.equals(getPackageName())) {
            lastSeenPkg = null; // ao voltar para o app anterior, registra de novo
            return;
        }
        if (pkg.equals("android") || pkg.equals(lastSeenPkg)) return;
        lastSeenPkg = pkg;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putLong(pkg, System.currentTimeMillis()).apply();
    }

    // ---------------------------------------------------------------- fila de "forçar interrupção"

    private void begin(List<String> packages) {
        queue.clear();
        queue.addAll(packages);
        failures.clear();
        total = queue.size();
        position = 0;
        stopped = 0;
        alreadyStopped = 0;
        next();
    }

    private final Runnable nextRun = new Runnable() {
        @Override
        public void run() {
            next();
        }
    };

    private final Runnable endDiag = new Runnable() {
        @Override
        public void run() {
            mode = IDLE;
            bringFront();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (mode == IDLE || mode == GAP) return;
            long age = SystemClock.uptimeMillis() - modeSince;
            if (mode == OPEN) {
                if (age > 9000) {
                    failures.add(label(current) + " (tela não reconhecida)");
                    backAndNext();
                } else {
                    stepOpen(age);
                }
            } else if (mode == SETTLE) {
                stepSettle(age);
            } else if (mode == DIAG) {
                stepDiag(age);
            }
            if (mode == OPEN || mode == SETTLE || mode == DIAG) {
                handler.removeCallbacks(tick);
                handler.postDelayed(tick, 400);
            }
        }
    };

    private void setMode(int m) {
        mode = m;
        modeSince = SystemClock.uptimeMillis();
    }

    private void next() {
        handler.removeCallbacks(tick);
        current = queue.poll();
        if (current == null) {
            complete();
            return;
        }
        position++;
        clickTries = 0;
        confirmed = false;
        setMode(OPEN);
        toast("Parando " + label(current) + " (" + position + "/" + total + ")");
        if (!openDetails(current)) {
            failures.add(label(current) + " (não abriu as informações)");
            next();
            return;
        }
        handler.postDelayed(tick, 500);
    }

    private boolean openDetails(String pkg) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", pkg, null));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void stepOpen(long age) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        // evita agir na tela do app anterior enquanto a nova ainda não abriu
        boolean screenOk = age > 3500 || hasText(root, label(current));
        if (!screenOk) return;

        AccessibilityNodeInfo item = findContaining(root, FORCE_LABELS);
        if (item == null) return;

        AccessibilityNodeInfo target = clickableAncestor(item);
        if (!item.isEnabled() || !target.isEnabled()) {
            alreadyStopped++;
            backAndNext();
            return;
        }
        if (clickNode(item)) {
            stopped++;
            confirmed = false;
            setMode(SETTLE);
        } else if (++clickTries >= 3) {
            failures.add(label(current) + " (o item não aceitou o toque)");
            backAndNext();
        }
    }

    private void stepSettle(long age) {
        if (!confirmed) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                AccessibilityNodeInfo btn = findExact(root, CONFIRM_LABELS);
                if (btn != null && clickNode(btn)) {
                    confirmed = true;
                    modeSince = SystemClock.uptimeMillis();
                    return;
                }
            }
            if (age < 1400) return; // dá tempo para um diálogo aparecer, se existir
        } else if (age < 700) {
            return;
        }
        backAndNext();
    }

    private void backAndNext() {
        mode = GAP;
        handler.removeCallbacks(tick);
        performGlobalAction(GLOBAL_ACTION_BACK);
        handler.postDelayed(nextRun, 600);
    }

    private void complete() {
        mode = IDLE;
        handler.removeCallbacksAndMessages(null);
        StringBuilder r = new StringBuilder();
        r.append(stopped).append(" de ").append(total).append(" apps parados");
        if (alreadyStopped > 0) r.append(", ").append(alreadyStopped).append(" já estavam parados");
        if (!failures.isEmpty()) {
            r.append(". Falhas: ");
            for (int i = 0; i < failures.size(); i++) {
                if (i > 0) r.append("; ");
                r.append(failures.get(i));
            }
        }
        pendingReport = r.toString();
        bringFront();
        toast(pendingReport);
    }

    private void bringFront() {
        Intent i = new Intent(this, RecentsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- diagnóstico

    private void beginDiag(String pkg) {
        current = pkg;
        setMode(DIAG);
        if (!openDetails(pkg)) {
            pendingDump = "Não consegui abrir as informações de " + pkg + ".";
            mode = IDLE;
            bringFront();
            return;
        }
        handler.postDelayed(tick, 500);
    }

    private void stepDiag(long age) {
        if (age < 3500) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        StringBuilder sb = new StringBuilder();
        sb.append("App: ").append(current).append('\n');
        if (root == null) {
            sb.append("(nenhuma janela legível pela acessibilidade)\n");
        } else {
            sb.append("Janela: ").append(root.getPackageName()).append("\n\n");
            dump(root, 0, sb);
        }
        pendingDump = sb.toString();
        mode = GAP;
        handler.removeCallbacks(tick);
        performGlobalAction(GLOBAL_ACTION_BACK);
        handler.postDelayed(endDiag, 600);
    }

    private void dump(AccessibilityNodeInfo n, int depth, StringBuilder sb) {
        if (n == null || sb.length() > 7000) return;
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        if (t != null || d != null || n.isClickable()) {
            for (int i = 0; i < depth && i < 8; i++) sb.append(' ');
            CharSequence cn = n.getClassName();
            String c = cn == null ? "?" : cn.toString();
            sb.append(c.substring(c.lastIndexOf('.') + 1));
            if (t != null) sb.append(" \"").append(t).append('"');
            if (d != null) sb.append(" [").append(d).append(']');
            if (n.isClickable()) sb.append(" CLICK");
            if (!n.isEnabled()) sb.append(" OFF");
            if (n.isFocused()) sb.append(" FOCO");
            sb.append('\n');
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            dump(n.getChild(i), depth + 1, sb);
        }
    }

    // ---------------------------------------------------------------- busca e toque em nós

    private boolean hasText(AccessibilityNodeInfo root, String text) {
        List<AccessibilityNodeInfo> r = root.findAccessibilityNodeInfosByText(text);
        return r != null && !r.isEmpty();
    }

    private AccessibilityNodeInfo findContaining(AccessibilityNodeInfo root, String[] labels) {
        for (String l : labels) {
            List<AccessibilityNodeInfo> r = root.findAccessibilityNodeInfosByText(l);
            if (r != null && !r.isEmpty()) return r.get(0);
        }
        return null;
    }

    private AccessibilityNodeInfo findExact(AccessibilityNodeInfo root, String[] labels) {
        for (String l : labels) {
            List<AccessibilityNodeInfo> r = root.findAccessibilityNodeInfosByText(l);
            if (r == null) continue;
            for (AccessibilityNodeInfo n : r) {
                CharSequence t = n.getText();
                if (t != null && t.toString().trim().equalsIgnoreCase(l)) return n;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo c = n;
        for (int up = 0; c != null && up < 6; up++) {
            if (c.isClickable()) return c;
            c = c.getParent();
        }
        return n;
    }

    private boolean clickNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo c = n;
        for (int up = 0; c != null && up < 6; up++) {
            if (c.isClickable() && c.isEnabled()
                    && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            c = c.getParent();
        }
        return false;
    }

    private String label(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    private void toast(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }
}
