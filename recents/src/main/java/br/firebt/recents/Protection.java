package br.firebt.recents;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

/**
 * Lista de apps protegidos (whitelist): nunca entram na seleção automática
 * nem são parados pela automação. Já nascem protegidos o launcher padrão e os apps desta família.
 * O que o usuário marcar ou desmarcar à mão tem prioridade sobre o padrão.
 */
final class Protection {

    private static final String PREFS = "protected";

    private Protection() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Decide se um pacote é protegido, dado o launcher padrão já resolvido. */
    static boolean resolve(SharedPreferences p, String home, String pkg) {
        if (p.contains(pkg)) return p.getBoolean(pkg, false);
        return pkg.equals("br.firebt.recents")
                || pkg.equals("br.firebt.bluetooth")
                || (home != null && home.equals(pkg));
    }

    static void set(Context c, String pkg, boolean value) {
        prefs(c).edit().putBoolean(pkg, value).apply();
    }

    /** Pacote do launcher padrão, ou null se o Android pedir para escolher. */
    static String homePackage(Context c) {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null
                    && !"android".equals(ri.activityInfo.packageName)) {
                return ri.activityInfo.packageName;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
