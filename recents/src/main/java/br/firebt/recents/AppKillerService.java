package br.firebt.recents;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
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
    static final String HIDDEN_PREFS = "hidden";
    static final String RUN_PREFS = "run";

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
    private final List<String> stoppedPkgs = new ArrayList<>();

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
    private boolean quiet;

    private WindowManager wm;
    private View overlay;
    private TextView overlayApp;
    private TextView overlayCount;
    private View overlayFill;
    private int overlayBarWidth;

    // ---------------------------------------------------------------- API estática (usada pela tela)

    static boolean isEnabled() {
        return instance != null;
    }

    static boolean isBusy() {
        return instance != null && instance.mode != IDLE;
    }

    static boolean start(List<String> packages) {
        return start(packages, false);
    }

    /** quiet = true: não traz a tela Recentes de volta no fim; você fica onde estava. */
    static boolean start(List<String> packages, boolean quiet) {
        if (instance == null || instance.mode != IDLE || packages.isEmpty()) return false;
        instance.begin(packages, quiet);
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
        hideOverlay();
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

    private void begin(List<String> packages, boolean quietRun) {
        queue.clear();
        queue.addAll(packages);
        failures.clear();
        total = queue.size();
        position = 0;
        stopped = 0;
        alreadyStopped = 0;
        stoppedPkgs.clear();
        quiet = quietRun;
        showOverlay();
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
                    // apps sem "Forçar a interrupção" (bloatware da Amazon) saem da lista
                    getSharedPreferences(HIDDEN_PREFS, MODE_PRIVATE).edit()
                            .putBoolean(current, true).apply();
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
        updateOverlay();
        if (overlay == null) {
            toast("Parando " + label(current) + " (" + position + "/" + total + ")");
        }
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
            stoppedPkgs.add(current);
            getSharedPreferences(HIDDEN_PREFS, MODE_PRIVATE).edit().remove(current).apply();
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
        getSharedPreferences(RUN_PREFS, MODE_PRIVATE).edit()
                .putStringSet("stopped", new HashSet<String>(stoppedPkgs))
                .putLong("when", System.currentTimeMillis()).apply();
        hideOverlay();
        if (!quiet) bringFront();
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

    // ---------------------------------------------------------------- painel de progresso

    /** Cobre a tela com um painel enquanto as telas de configuração piscam por baixo. */
    private void showOverlay() {
        hideOverlay();
        try {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            float d = getResources().getDisplayMetrics().density;

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.setBackgroundColor(Color.argb(240, 12, 16, 24));
            int pad = (int) (48 * d);
            box.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(this);
            title.setText("Parando apps…");
            title.setTextSize(30);
            title.setTextColor(Color.WHITE);
            title.setGravity(Gravity.CENTER);
            box.addView(title);

            overlayApp = new TextView(this);
            overlayApp.setTextSize(22);
            overlayApp.setTextColor(Color.rgb(170, 180, 195));
            overlayApp.setGravity(Gravity.CENTER);
            overlayApp.setPadding(0, (int) (12 * d), 0, 0);
            box.addView(overlayApp);

            overlayBarWidth = (int) (480 * d);
            FrameLayout track = new FrameLayout(this);
            GradientDrawable tbg = new GradientDrawable();
            tbg.setCornerRadius(5 * d);
            tbg.setColor(Color.argb(60, 255, 255, 255));
            track.setBackground(tbg);
            overlayFill = new View(this);
            GradientDrawable fbg = new GradientDrawable();
            fbg.setCornerRadius(5 * d);
            fbg.setColor(Color.rgb(102, 217, 140));
            overlayFill.setBackground(fbg);
            track.addView(overlayFill, new FrameLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(overlayBarWidth, (int) (10 * d));
            tlp.topMargin = (int) (28 * d);
            box.addView(track, tlp);

            overlayCount = new TextView(this);
            overlayCount.setTextSize(18);
            overlayCount.setTextColor(Color.rgb(120, 130, 145));
            overlayCount.setGravity(Gravity.CENTER);
            overlayCount.setPadding(0, (int) (14 * d), 0, 0);
            box.addView(overlayCount);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            wm.addView(box, lp);
            overlay = box;
        } catch (Throwable t) {
            overlay = null; // sem painel: segue com avisos pequenos
        }
    }

    private void updateOverlay() {
        if (overlay == null) return;
        try {
            overlayApp.setText(label(current));
            overlayCount.setText(position + " de " + total);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) overlayFill.getLayoutParams();
            lp.width = Math.max(1, overlayBarWidth * (position - 1) / Math.max(total, 1));
            overlayFill.setLayoutParams(lp);
        } catch (Throwable ignored) {
        }
    }

    private void hideOverlay() {
        if (overlay != null && wm != null) {
            try {
                wm.removeView(overlay);
            } catch (Throwable ignored) {
            }
        }
        overlay = null;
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
