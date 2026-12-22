package br.firebt.bluetooth;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recentes: lista os apps que foram abertos e ainda não foram parados, com seleção múltipla,
 * e força a parada de todos os marcados automaticamente pelo serviço de acessibilidade.
 *
 * A lista vem de três fontes combinadas:
 *  - apps que NÃO estão no estado "parado" (ApplicationInfo.FLAG_STOPPED), que é exatamente
 *    o estado que "Forçar a interrupção" restaura;
 *  - o registro do serviço de acessibilidade (qual app foi para a frente e quando);
 *  - o acesso de uso do Android, se estiver liberado.
 */
public class RecentsActivity extends Activity {

    /** Escala da interface (1.0 = tamanho original do Fire TV). */
    private static final float UI_SCALE = 1.25f;

    private static final int COLOR_GREEN = Color.rgb(46, 160, 90);
    private static final int COLOR_GREEN_TEXT = Color.rgb(102, 217, 140);
    private static final int COLOR_ORANGE = Color.rgb(230, 140, 20);
    private static final int COLOR_MUTED = Color.rgb(170, 180, 195);
    private static final int COLOR_ACTION = Color.rgb(130, 190, 255);
    private static final int COLOR_RED = Color.rgb(255, 128, 118);
    private static final int COLOR_AMBER = Color.rgb(255, 202, 90);

    private static final int A_FORCE = 0;
    private static final int A_QUICK = 1;
    private static final int A_SELECT = 2;
    private static final int A_SYSTEM = 3;
    private static final int A_DIAG = 4;
    private static final int A_ACCESS = 5;
    private static final int A_USAGE = 6;
    private static final int A_COUNT = 7;

    private static class AppItem {
        String pkg;
        String label;
        long last;
        boolean system;
        boolean running;
        ApplicationInfo info;
        Drawable icon;
    }

    private final List<AppItem> apps = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private boolean showSystem;
    private boolean usageAvailable;
    private String report = "";

    private ListView list;
    private TextView status;
    private Rows rows;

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
        if (r != null) report = r;
        reload();
        String dump = AppKillerService.takeDump();
        if (dump != null) showDump(dump);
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

        rows = new Rows();
        list = new ListView(this);
        list.setAdapter(rows);
        list.setSelector(new ColorDrawable(Color.argb(110, 33, 150, 243)));
        list.setDivider(new ColorDrawable(Color.argb(40, 255, 255, 255)));
        list.setDividerHeight(1);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                onRowClick(position);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView hint = new TextView(this);
        hint.setText("OK: marcar / desmarcar   |   Botão Menu: forçar parada nos marcados");
        hint.setTextSize(12);
        hint.setTextColor(Color.rgb(120, 130, 145));
        hint.setPadding(0, dp(6), 0, 0);
        root.addView(hint);

        setContentView(root);
        list.requestFocus();
    }

    private class Rows extends BaseAdapter {
        @Override
        public int getCount() {
            return apps.size() + A_COUNT;
        }

        @Override
        public Object getItem(int position) {
            return position < apps.size() ? apps.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (position < apps.size()) return appRow(apps.get(position));
            return actionRow(position - apps.size());
        }
    }

    private LinearLayout newRow(int topPadding) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(6) + topPadding, dp(16), dp(6));
        row.setMinimumHeight(dp(44) + topPadding);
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

    private View appRow(AppItem a) {
        boolean sel = selected.contains(a.pkg);
        LinearLayout row = newRow(0);
        row.addView(glyph(sel ? R.drawable.ic_check_on : R.drawable.ic_check_off,
                sel ? COLOR_GREEN_TEXT : COLOR_MUTED));

        ImageView appIcon = new ImageView(this);
        if (a.icon == null) a.icon = a.info.loadIcon(getPackageManager());
        appIcon.setImageDrawable(a.icon);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(32), dp(32));
        ilp.rightMargin = dp(12);
        row.addView(appIcon, ilp);

        row.addView(nameView(a.label, sel));

        if (a.running) {
            addChip(row, "Rodando", COLOR_GREEN);
        } else if (a.last > 0) {
            addChip(row, ago(a.last), Color.argb(70, 255, 255, 255));
        }
        if (a.system) addChip(row, "Sistema", Color.argb(70, 255, 255, 255));
        return row;
    }

    private View actionRow(int action) {
        int n = selected.size();
        switch (action) {
            case A_FORCE: {
                LinearLayout row = newRow(dp(14));
                row.addView(glyph(R.drawable.ic_kill, COLOR_RED));
                row.addView(nameView("Forçar parada nos selecionados (" + n + ")", true));
                return row;
            }
            case A_QUICK: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_flash, COLOR_AMBER));
                row.addView(nameView("Encerrar rápido em segundo plano (" + n + ")", false));
                return row;
            }
            case A_SELECT: {
                boolean all = !apps.isEmpty() && selected.size() == apps.size();
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_check_on, COLOR_ACTION));
                row.addView(nameView(all ? "Limpar seleção" : "Selecionar todos", false));
                return row;
            }
            case A_SYSTEM: {
                LinearLayout row = newRow(0);
                row.addView(glyph(R.drawable.ic_settings, COLOR_ACTION));
                row.addView(nameView(showSystem ? "Ocultar apps do sistema"
                        : "Mostrar apps do sistema", false));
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

    private Map<String, Long> usageTimes() {
        Map<String, Long> m = new HashMap<>();
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            List<UsageStats> l = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY, now - 7L * 24 * 3600 * 1000, now);
            if (l != null) {
                for (UsageStats u : l) {
                    Long old = m.get(u.getPackageName());
                    if (old == null || u.getLastTimeUsed() > old) {
                        m.put(u.getPackageName(), u.getLastTimeUsed());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    private Set<String> runningPackages() {
        Set<String> s = new HashSet<>();
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> l = am.getRunningAppProcesses();
            if (l != null) {
                for (ActivityManager.RunningAppProcessInfo info : l) {
                    if (info.pkgList == null) continue;
                    for (String p : info.pkgList) s.add(p);
                }
            }
        } catch (Throwable ignored) {
        }
        return s;
    }

    private void reload() {
        String selPkg = null;
        int selAction = -1;
        int p = list.getSelectedItemPosition();
        if (p >= 0 && p < apps.size()) {
            selPkg = apps.get(p).pkg;
        } else if (p >= apps.size() && p < apps.size() + A_COUNT) {
            selAction = p - apps.size();
        }

        PackageManager pm = getPackageManager();
        Map<String, ?> seen = getSharedPreferences(AppKillerService.PREFS, MODE_PRIVATE).getAll();
        Map<String, Long> usage = usageTimes();
        usageAvailable = !usage.isEmpty();
        Set<String> running = runningPackages();
        // só confia na lista de processos se o Fire OS devolver mais do que o próprio app
        boolean runningReliable = running.size() > 3;

        apps.clear();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            String pkg = ai.packageName;
            if (pkg.equals(getPackageName())) continue;
            if (!ai.enabled) continue;
            if ((ai.flags & ApplicationInfo.FLAG_STOPPED) != 0) continue;

            boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    && pm.getLaunchIntentForPackage(pkg) == null
                    && pm.getLeanbackLaunchIntentForPackage(pkg) == null;
            if (sys && !showSystem) continue;

            AppItem a = new AppItem();
            a.pkg = pkg;
            a.info = ai;
            a.system = sys;
            CharSequence lbl = ai.loadLabel(pm);
            a.label = lbl == null ? pkg : lbl.toString();

            long last = 0;
            Object s = seen.get(pkg);
            if (s instanceof Long) last = (Long) s;
            Long u = usage.get(pkg);
            if (u != null && u > last) last = u;
            a.last = last;
            a.running = runningReliable && running.contains(pkg);
            apps.add(a);
        }

        Collections.sort(apps, new Comparator<AppItem>() {
            @Override
            public int compare(AppItem x, AppItem y) {
                if (x.running != y.running) return x.running ? -1 : 1;
                if (x.last != y.last) return x.last > y.last ? -1 : 1;
                return x.label.compareToIgnoreCase(y.label);
            }
        });

        Set<String> present = new HashSet<>();
        for (AppItem a : apps) present.add(a.pkg);
        selected.retainAll(present);

        rows.notifyDataSetChanged();

        if (selPkg != null) {
            for (int i = 0; i < apps.size(); i++) {
                if (apps.get(i).pkg.equals(selPkg)) {
                    list.setSelection(i);
                    break;
                }
            }
        } else if (selAction >= 0) {
            list.setSelection(apps.size() + selAction);
        }

        StringBuilder st = new StringBuilder();
        st.append(apps.size()).append(" apps abertos e ainda não parados");
        if (!AppKillerService.isEnabled()) st.append("  •  acessibilidade desligada");
        if (!report.isEmpty()) st.append("\n").append(report);
        status.setText(st.toString());
    }

    // ---------------------------------------------------------------- ações

    private void onRowClick(int position) {
        if (position < apps.size()) {
            String pkg = apps.get(position).pkg;
            if (!selected.remove(pkg)) selected.add(pkg);
            rows.notifyDataSetChanged();
            return;
        }
        switch (position - apps.size()) {
            case A_FORCE:
                runForceStop();
                break;
            case A_QUICK:
                runQuickKill();
                break;
            case A_SELECT:
                if (!apps.isEmpty() && selected.size() == apps.size()) {
                    selected.clear();
                } else {
                    for (AppItem a : apps) selected.add(a.pkg);
                }
                rows.notifyDataSetChanged();
                break;
            case A_SYSTEM:
                showSystem = !showSystem;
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

    private List<String> selectedInListOrder() {
        List<String> order = new ArrayList<>();
        for (AppItem a : apps) {
            if (selected.contains(a.pkg)) order.add(a.pkg);
        }
        return order;
    }

    private void runForceStop() {
        if (selected.isEmpty()) {
            toast("Marque apps com OK primeiro.");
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
        List<String> order = selectedInListOrder();
        selected.clear();
        report = "";
        AppKillerService.start(order);
    }

    private void runQuickKill() {
        if (selected.isEmpty()) {
            toast("Marque apps com OK primeiro.");
            return;
        }
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        int n = 0;
        for (String pkg : new ArrayList<>(selected)) {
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
        if (!selected.isEmpty()) {
            pkg = selectedInListOrder().get(0);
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
        Set<String> run = runningPackages();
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
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            runForceStop();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
