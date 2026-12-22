package br.firebt.recents;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Recentes: lista os apps abertos e ainda não parados, em seções, com seleção múltipla,
 * e força a parada dos marcados automaticamente pelo serviço de acessibilidade.
 *
 * Teclas: OK marca/desmarca. Segurar OK, Play/Pausa ou Menu (sobre um app) protege/desprotege.
 * Menu fora de um app força a parada dos marcados.
 */
public class RecentsActivity extends Activity {

    /** Escala da interface (1.0 = tamanho original do Fire TV). */
    private static final float UI_SCALE = 1.25f;

    private static final int COLOR_GREEN = Color.rgb(46, 160, 90);
    private static final int COLOR_GREEN_TEXT = Color.rgb(102, 217, 140);
    private static final int COLOR_BLUE = Color.rgb(21, 101, 192);
    private static final int COLOR_ORANGE = Color.rgb(230, 140, 20);
    private static final int COLOR_MUTED = Color.rgb(170, 180, 195);
    private static final int COLOR_ACTION = Color.rgb(130, 190, 255);
    private static final int COLOR_RED = Color.rgb(255, 128, 118);
    private static final int COLOR_AMBER = Color.rgb(255, 202, 90);
    private static final int COLOR_CHIP = Color.argb(70, 255, 255, 255);

    private static final int A_FORCE = 0;
    private static final int A_CLEAN = 1;
    private static final int A_QUICK = 2;
    private static final int A_SELECT = 3;
    private static final int A_SYSTEM = 4;
    private static final int A_DIAG = 5;
    private static final int A_ACCESS = 6;
    private static final int A_USAGE = 7;
    private static final int A_COUNT = 8;

    private static final int T_APP = 0;
    private static final int T_HEADER = 1;
    private static final int T_ACTION = 2;

    private static class Row {
        int type;
        AppScanner.AppEntry app;
        String text;
        int action;
    }

    private final List<AppScanner.AppEntry> apps = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();

    private boolean showAll;
    private boolean usageAvailable;
    private boolean preselect = true;
    private boolean firstFocus = true;
    private int restartedCount;
    private String report = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable reloadRun = new Runnable() {
        @Override
        public void run() {
            reload();
        }
    };

    private ListView list;
    private TextView status;
    private RowsAdapter adapter;

    // ---------------------------------------------------------------- ciclo de vida

    @Override
    protected void attachBaseContext(Context base) {
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.densityDpi = Math.round(c.densityDpi * UI_SCALE);
        super.attachBaseContext(base.createConfigurationContext(c));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        String r = AppKillerService.takeReport();
        if (r != null) {
            report = r;
            preselect = true;
        }
        reload();
        if (r != null) {
            // o sistema pode religar apps logo depois de parados: confere de novo
            handler.removeCallbacks(reloadRun);
            handler.postDelayed(reloadRun, 3000);
            handler.postDelayed(reloadRun, 9000);
        }
        String dump = AppKillerService.takeDump();
        if (dump != null) showDump(dump);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(reloadRun);
    }

    // ---------------------------------------------------------------- interface

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(40), dp(24), dp(40), dp(16));
        root.setBackgroundColor(Color.rgb(18, 22, 30));

        TextView title = new TextView(this);
        title.setText("Recentes");
        title.setTextSize(26);
        title.setTextColor(Color.WHITE);
        title.setPadding(0, 0, 0, dp(4));
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(COLOR_MUTED);
        status.setPadding(0, 0, 0, dp(8));
        root.addView(status);

        adapter = new RowsAdapter();
        list = new ListView(this);
        list.setAdapter(adapter);
        list.setSelector(new ColorDrawable(Color.argb(160, 33, 150, 243)));
        list.setDivider(new ColorDrawable(Color.argb(30, 255, 255, 255)));
        list.setDividerHeight(1);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                onRowClick(position);
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= rows.size()) return false;
                Row r = rows.get(position);
                if (r.type != T_APP) return false;
                toggleProtect(r.app);
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView hint = new TextView(this);
        hint.setText("OK: marcar   |   Segurar OK, Play/Pausa ou Menu: proteger   |   Menu nas ações: forçar parada");
        hint.setTextSize(12);
        hint.setTextColor(Color.rgb(120, 130, 145));
        hint.setPadding(0, dp(6), 0, 0);
        root.addView(hint);

        setContentView(root);
        list.requestFocus();
    }

    private class RowsAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return rows.get(position).type != T_HEADER;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row r = rows.get(position);
            if (r.type == T_HEADER) return headerRow(r.text);
            if (r.type == T_APP) return appRow(r.app);
            return actionRow(r.action);
        }
    }

    private LinearLayout newRow(int topPadding) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(6) + topPadding, dp(16), dp(6));
        row.setMinimumHeight(dp(48) + topPadding);
        return row;
    }

    private ImageView glyph(int res, int color) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(24), dp(24));
        lp.rightMargin = dp(14);
        iv.setLayoutParams(lp);
        return iv;
    }

    private TextView nameView(String text, boolean bold) {
        TextView name = new TextView(this);
        name.setText(text);
        name.setTextSize(17);
        name.setTextColor(Color.WHITE);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return name;
    }

    private void addChip(LinearLayout row, String text, int color) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(13);
        chip.setTypeface(Typeface.DEFAULT_BOLD);
        chip.setTextColor(Color.WHITE);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(12), dp(3), dp(12), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(color);
        chip.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        row.addView(chip, lp);
    }

    private View headerRow(String text) {
        TextView t = new TextView(this);
        t.setText(text.toUpperCase());
        t.setTextSize(12);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(COLOR_MUTED);
        t.setPadding(dp(16), dp(16), dp(16), dp(4));
        return t;
    }

    private View appRow(AppScanner.AppEntry a) {
        boolean sel = selected.contains(a.pkg);
        LinearLayout row = newRow(0);
        if (a.isProtected) {
            row.addView(glyph(R.drawable.ic_lock, COLOR_ACTION));
        } else {
            row.addView(glyph(sel ? R.drawable.ic_check_on : R.drawable.ic_check_off,
                    sel ? COLOR_GREEN_TEXT : COLOR_MUTED));
        }

        ImageView appIcon = new ImageView(this);
        if (a.icon == null) a.icon = a.info.loadIcon(getPackageManager());
        appIcon.setImageDrawable(a.icon);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(40));
        ilp.rightMargin = dp(14);
        row.addView(appIcon, ilp);

        row.addView(nameView(a.label, sel));

        if (a.isProtected) addChip(row, "Protegido", COLOR_BLUE);
        if (a.restarted) {
            addChip(row, "Reiniciou", COLOR_ORANGE);
        } else if (a.running) {
            addChip(row, "Rodando", COLOR_GREEN);
        } else if (a.last > 0) {
            addChip(row, ago(a.last), COLOR_CHIP);
        }
        if (a.system) addChip(row, "Sistema", COLOR_CHIP);
        if (a.hidden) addChip(row, "Oculto", COLOR_CHIP);
        return row;
    }

    private View actionRow(int action) {
        int n = selected.size();
        switch (action) {
            case A_FORCE: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_kill, COLOR_RED));
                row.addView(nameView("Forçar parada nos marcados (" + n + ")", true));
                return row;
            }
            case A_CLEAN: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_sparkle, COLOR_GREEN_TEXT));
                row.addView(nameView("Limpar tudo (" + cleanable().size()
                        + " não protegidos, ignora a seleção)", true));
                return row;
            }
            case A_QUICK: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_flash, COLOR_AMBER));
                row.addView(nameView("Encerrar rápido em segundo plano (" + n + ")", false));
                return row;
            }
            case A_SELECT: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_check_on, COLOR_ACTION));
                row.addView(nameView(allSelected() ? "Limpar seleção"
                        : "Marcar todos (menos protegidos)", false));
                return row;
            }
            case A_SYSTEM: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_settings, COLOR_ACTION));
                row.addView(nameView(showAll ? "Ocultar apps do sistema e ocultos"
                        : "Mostrar apps do sistema e ocultos", false));
                return row;
            }
            case A_DIAG: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_search, COLOR_ACTION));
                row.addView(nameView("Diagnóstico da acessibilidade", false));
                return row;
            }
            case A_ACCESS: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_settings, COLOR_ACTION));
                row.addView(nameView("Acessibilidade do Recentes", false));
                if (AppKillerService.isEnabled()) {
                    addChip(row, "Ativa", COLOR_GREEN);
                } else {
                    addChip(row, "Desligada", COLOR_ORANGE);
                }
                return row;
            }
            default: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_settings, COLOR_ACTION));
                row.addView(nameView("Acesso de uso (melhora a ordem)", false));
                if (usageAvailable) {
                    addChip(row, "Ativo", COLOR_GREEN);
                } else {
                    addChip(row, "Desligado", COLOR_ORANGE);
                }
                return row;
            }
        }
    }

    private String ago(long t) {
        long s = (System.currentTimeMillis() - t) / 1000;
        if (s < 60) return "agora";
        if (s < 3600) return (s / 60) + " min";
        if (s < 86400) return (s / 3600) + " h";
        return (s / 86400) + " d";
    }

    // ---------------------------------------------------------------- dados

    private boolean allSelected() {
        int selectable = 0;
        for (AppScanner.AppEntry a : apps) {
            if (!a.isProtected) selectable++;
        }
        return selectable > 0 && selected.size() >= selectable;
    }

    private void reload() {
        String focusPkg = null;
        int focusAction = -1;
        int p = list.getSelectedItemPosition();
        if (p >= 0 && p < rows.size()) {
            Row cur = rows.get(p);
            if (cur.type == T_APP) {
                focusPkg = cur.app.pkg;
            } else if (cur.type == T_ACTION) {
                focusAction = cur.action;
            }
        }

        AppScanner.Scan scan = AppScanner.scan(this, showAll);
        apps.clear();
        apps.addAll(scan.apps);
        usageAvailable = scan.usageAvailable;
        restartedCount = scan.restarted;

        // apps que já foram parados saem da lista e deixam de estar marcados
        Set<String> present = new HashSet<>();
        for (AppScanner.AppEntry a : apps) {
            present.add(a.pkg);
            if (a.isProtected) selected.remove(a.pkg);
        }
        selected.retainAll(present);

        if (preselect) {
            preselect = false;
            for (AppScanner.AppEntry a : apps) {
                if (!a.isProtected && !a.system && !a.hidden) selected.add(a.pkg);
            }
        }

        buildRows();
        adapter.notifyDataSetChanged();

        int target = -1;
        if (firstFocus) {
            firstFocus = false;
            target = indexOfAction(A_FORCE);
        } else if (focusPkg != null) {
            target = indexOfApp(focusPkg);
            if (target < 0) target = indexOfAction(A_FORCE);
        } else if (focusAction >= 0) {
            target = indexOfAction(focusAction);
        }
        if (target >= 0) list.setSelection(target);

        updateStatus();
    }

    private void buildRows() {
        rows.clear();
        long now = System.currentTimeMillis();
        List<AppScanner.AppEntry> running = new ArrayList<>();
        List<AppScanner.AppEntry> hour = new ArrayList<>();
        List<AppScanner.AppEntry> day = new ArrayList<>();
        List<AppScanner.AppEntry> old = new ArrayList<>();
        List<AppScanner.AppEntry> prot = new ArrayList<>();
        for (AppScanner.AppEntry a : apps) {
            if (a.isProtected) {
                prot.add(a);
            } else if (a.running) {
                running.add(a);
            } else if (a.last > 0 && now - a.last <= 3600000L) {
                hour.add(a);
            } else if (a.last > 0 && now - a.last <= 86400000L) {
                day.add(a);
            } else {
                old.add(a);
            }
        }
        addSection("Rodando agora", running);
        addSection("Usados na última hora", hour);
        addSection("Hoje", day);
        addSection("Mais antigos", old);
        addSection("Protegidos", prot);

        Row h = new Row();
        h.type = T_HEADER;
        h.text = "Ações";
        rows.add(h);
        for (int k = 0; k < A_COUNT; k++) {
            Row r = new Row();
            r.type = T_ACTION;
            r.action = k;
            rows.add(r);
        }
    }

    private void addSection(String title, List<AppScanner.AppEntry> items) {
        if (items.isEmpty()) return;
        Row h = new Row();
        h.type = T_HEADER;
        h.text = title + " (" + items.size() + ")";
        rows.add(h);
        for (AppScanner.AppEntry a : items) {
            Row r = new Row();
            r.type = T_APP;
            r.app = a;
            rows.add(r);
        }
    }

    private int indexOfApp(String pkg) {
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.type == T_APP && r.app.pkg.equals(pkg)) return i;
        }
        return -1;
    }

    private int indexOfAction(int action) {
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.type == T_ACTION && r.action == action) return i;
        }
        return -1;
    }

    private void updateStatus() {
        StringBuilder st = new StringBuilder();
        st.append(apps.size()).append(" apps abertos  •  ").append(selected.size()).append(" marcados");
        if (restartedCount > 0) st.append("  •  ").append(restartedCount).append(" voltaram sozinhos");
        if (!AppKillerService.isEnabled()) st.append("  •  acessibilidade desligada");
        if (!report.isEmpty()) st.append("\n").append(report);
        status.setText(st.toString());
    }

    // ---------------------------------------------------------------- ações

    private void onRowClick(int position) {
        if (position < 0 || position >= rows.size()) return;
        Row r = rows.get(position);
        if (r.type == T_APP) {
            if (r.app.isProtected) {
                toast(r.app.label + " está protegido. Segure OK para desproteger.");
                return;
            }
            if (!selected.remove(r.app.pkg)) selected.add(r.app.pkg);
            adapter.notifyDataSetChanged();
            updateStatus();
            return;
        }
        if (r.type != T_ACTION) return;
        switch (r.action) {
            case A_FORCE:
                runForceStop();
                break;
            case A_CLEAN:
                runCleanAll();
                break;
            case A_QUICK:
                runQuickKill();
                break;
            case A_SELECT:
                if (allSelected()) {
                    selected.clear();
                } else {
                    for (AppScanner.AppEntry a : apps) {
                        if (!a.isProtected) selected.add(a.pkg);
                    }
                }
                adapter.notifyDataSetChanged();
                updateStatus();
                break;
            case A_SYSTEM:
                showAll = !showAll;
                reload();
                break;
            case A_DIAG:
                runDiagnose();
                break;
            case A_ACCESS:
                openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS,
                        "Abra Configurações > Acessibilidade e ative \"Recentes\".");
                break;
            default:
                openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS,
                        "Esta tela não existe neste Fire OS. A ordem usa só o registro da acessibilidade.");
                break;
        }
    }

    private void toggleProtect(AppScanner.AppEntry a) {
        boolean now = !a.isProtected;
        Protection.set(this, a.pkg, now);
        if (now) selected.remove(a.pkg);
        toast(a.label + (now ? " protegido" : " desprotegido"));
        reload();
    }

    private List<String> selectedInListOrder() {
        List<String> order = new ArrayList<>();
        for (AppScanner.AppEntry a : apps) {
            if (selected.contains(a.pkg) && !a.isProtected) order.add(a.pkg);
        }
        return order;
    }

    /** Apps que o "Limpar tudo" para: tudo que é visível, não protegido e não está oculto. */
    private List<String> cleanable() {
        List<String> out = new ArrayList<>();
        for (AppScanner.AppEntry a : apps) {
            if (!a.isProtected && !a.system && !a.hidden) out.add(a.pkg);
        }
        return out;
    }

    private void runForceStop() {
        startRun(selectedInListOrder(), "Marque apps com OK primeiro.");
    }

    private void runCleanAll() {
        startRun(cleanable(), "Nada para limpar.");
    }

    private void startRun(List<String> order, String emptyMessage) {
        if (order.isEmpty()) {
            toast(emptyMessage);
            return;
        }
        if (!AppKillerService.isEnabled()) {
            toast("Ative a acessibilidade \"Recentes\" primeiro.");
            openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS,
                    "Abra Configurações > Acessibilidade e ative \"Recentes\".");
            return;
        }
        if (AppKillerService.isBusy()) {
            toast("Já tem uma execução em andamento.");
            return;
        }
        selected.clear();
        report = "";
        AppKillerService.start(order);
    }

    private void runQuickKill() {
        List<String> order = selectedInListOrder();
        if (order.isEmpty()) {
            toast("Marque apps com OK primeiro.");
            return;
        }
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        int n = 0;
        for (String pkg : order) {
            try {
                am.killBackgroundProcesses(pkg);
                n++;
            } catch (Throwable ignored) {
            }
        }
        selected.clear();
        report = n + " app(s) encerrados em segundo plano (podem voltar sozinhos).";
        reload();
    }

    private void runDiagnose() {
        if (!AppKillerService.isEnabled()) {
            toast("Ative a acessibilidade \"Recentes\" primeiro.");
            openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS,
                    "Abra Configurações > Acessibilidade e ative \"Recentes\".");
            return;
        }
        String pkg = null;
        List<String> sel = selectedInListOrder();
        if (!sel.isEmpty()) {
            pkg = sel.get(0);
        } else if (!apps.isEmpty()) {
            pkg = apps.get(0).pkg;
        }
        if (pkg == null) {
            toast("Nenhum app na lista.");
            return;
        }
        if (!AppKillerService.diagnose(pkg)) {
            toast("Já tem uma execução em andamento.");
            return;
        }
        toast("Lendo a tela de informações do app…");
    }

    private void openSettings(String action, String fallbackMessage) {
        try {
            startActivity(new Intent(action));
        } catch (Exception e) {
            toast(fallbackMessage);
        }
    }

    private void showDump(String text) {
        Set<String> run = AppScanner.runningPackages(this);
        StringBuilder sb = new StringBuilder();
        sb.append("Processos visíveis a este app: ").append(run.size()).append('\n');
        if (run.size() <= 12) sb.append(run).append('\n');
        sb.append('\n').append(text);

        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextSize(11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(Color.WHITE);
        tv.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.setFocusable(true);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("O que a acessibilidade viu")
                .setView(sv)
                .setPositiveButton("Fechar", null)
                .show();
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            int p = list.getSelectedItemPosition();
            Row r = (p >= 0 && p < rows.size()) ? rows.get(p) : null;
            if (r != null && r.type == T_APP) {
                toggleProtect(r.app);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                runForceStop();
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
