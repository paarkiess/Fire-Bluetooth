package br.firebt.recents;

import android.app.ActivityManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Monta a lista de apps "abertos e ainda não parados", usada pela tela Recentes
 * e pelo "Limpar tudo".
 *
 * Fontes combinadas:
 *  - apps que NÃO estão no estado "parado" (ApplicationInfo.FLAG_STOPPED), o estado que
 *    "Forçar a interrupção" restaura;
 *  - o registro do serviço de acessibilidade (qual app foi para a frente e quando);
 *  - o acesso de uso do Android, se estiver liberado;
 *  - a lista de processos, se o Fire OS devolver mais do que o próprio app.
 */
final class AppScanner {

    static class AppEntry {
        String pkg;
        String label;
        long last;
        boolean system;
        boolean running;
        boolean hidden;
        boolean restarted;
        boolean isProtected;
        ApplicationInfo info;
        Drawable icon;
    }

    static class Scan {
        final List<AppEntry> apps = new ArrayList<>();
        boolean usageAvailable;
        int restarted;
    }

    private AppScanner() {
    }

    static Scan scan(Context ctx, boolean showAll) {
        PackageManager pm = ctx.getPackageManager();
        Map<String, ?> seen = ctx.getSharedPreferences(AppKillerService.PREFS, Context.MODE_PRIVATE).getAll();
        SharedPreferences hiddenPrefs = ctx.getSharedPreferences(AppKillerService.HIDDEN_PREFS, Context.MODE_PRIVATE);
        SharedPreferences runPrefs = ctx.getSharedPreferences(AppKillerService.RUN_PREFS, Context.MODE_PRIVATE);
        SharedPreferences protPrefs = Protection.prefs(ctx);
        String home = Protection.homePackage(ctx);

        Map<String, Long> usage = usageTimes(ctx);
        Set<String> running = runningPackages(ctx);
        // só confia na lista de processos se o Fire OS devolver mais do que o próprio app
        boolean runningReliable = running.size() > 3;

        Set<String> mine = runPrefs.getStringSet("stopped", new HashSet<String>());
        boolean recentRun = System.currentTimeMillis() - runPrefs.getLong("when", 0) < 10 * 60 * 1000L;

        Scan out = new Scan();
        out.usageAvailable = !usage.isEmpty();

        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            String pkg = ai.packageName;
            if (pkg.equals(ctx.getPackageName())) continue;
            // as Configurações são reabertas pela própria automação, então nunca entram na lista
            if (pkg.equals("com.android.settings") || pkg.startsWith("com.amazon.tv.settings")) continue;
            if (!ai.enabled) continue;
            if ((ai.flags & ApplicationInfo.FLAG_STOPPED) != 0) continue;

            boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    && pm.getLaunchIntentForPackage(pkg) == null
                    && pm.getLeanbackLaunchIntentForPackage(pkg) == null;
            if (sys && !showAll) continue;
            boolean isHidden = hiddenPrefs.getBoolean(pkg, false);
            if (isHidden && !showAll) continue;

            AppEntry a = new AppEntry();
            a.pkg = pkg;
            a.info = ai;
            a.system = sys;
            a.hidden = isHidden;
            a.isProtected = Protection.resolve(protPrefs, home, pkg);
            a.restarted = recentRun && mine.contains(pkg);
            if (a.restarted) out.restarted++;
            CharSequence lbl = ai.loadLabel(pm);
            a.label = lbl == null ? pkg : lbl.toString();

            long last = 0;
            Object s = seen.get(pkg);
            if (s instanceof Long) last = (Long) s;
            Long u = usage.get(pkg);
            if (u != null && u > last) last = u;
            a.last = last;
            a.running = runningReliable && running.contains(pkg);
            out.apps.add(a);
        }

        Collections.sort(out.apps, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry x, AppEntry y) {
                if (x.running != y.running) return x.running ? -1 : 1;
                if (x.last != y.last) return x.last > y.last ? -1 : 1;
                return x.label.compareToIgnoreCase(y.label);
            }
        });
        return out;
    }

    static Map<String, Long> usageTimes(Context ctx) {
        Map<String, Long> m = new HashMap<>();
        try {
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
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

    static Set<String> runningPackages(Context ctx) {
        Set<String> s = new HashSet<>();
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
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
}
