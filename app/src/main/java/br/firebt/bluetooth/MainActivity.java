package br.firebt.bluetooth;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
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
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Gerenciador de Bluetooth para Fire TV, navegável só com o controle remoto.
 * Usa a API pública de Bluetooth do Android (pareados, busca, pareamento)
 * e, para conectar/desconectar áudio, os métodos ocultos de BluetoothA2dp via reflection.
 *
 * A lista tem uma seleção só: os aparelhos primeiro e, no fim, duas linhas de ação
 * ("Buscar novos" e "Bluetooth da Amazon").
 */
public class MainActivity extends Activity {

    /** Escala da interface (1.0 = tamanho original do Fire TV). Aumente para tudo ficar maior. */
    private static final float UI_SCALE = 1.25f;

    /**
     * Componente exato da tela de Bluetooth da Amazon, quando for conhecido.
     * Exemplo: AMAZON_BT_PACKAGE = "com.amazon.tv.settings.v2", AMAZON_BT_CLASS = "...Activity".
     * Se ficar vazio, o app procura sozinho as telas de Bluetooth dos pacotes de configurações.
     */
    private static final String AMAZON_BT_PACKAGE = "";
    private static final String AMAZON_BT_CLASS = "";

    private static final int REQ_LOCATION = 1;

    private static final int COLOR_GREEN = Color.rgb(46, 160, 90);
    private static final int COLOR_GREEN_TEXT = Color.rgb(102, 217, 140);
    private static final int COLOR_BLUE = Color.rgb(21, 101, 192);
    private static final int COLOR_ORANGE = Color.rgb(230, 140, 20);
    private static final int COLOR_MUTED = Color.rgb(170, 180, 195);
    private static final int COLOR_ACTION = Color.rgb(130, 190, 255);

    private static final int ACTION_SCAN = 0;
    private static final int ACTION_AMAZON = 1;
    private static final int ACTION_COUNT = 2;

    private BluetoothAdapter adapter;
    private BluetoothA2dp a2dp;
    private boolean scanning;

    private final List<BluetoothDevice> items = new ArrayList<>();
    private final Set<BluetoothDevice> found = new LinkedHashSet<>();

    private DeviceAdapter listAdapter;
    private ListView list;
    private TextView status;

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
        adapter = BluetoothAdapter.getDefaultAdapter();
        buildUi();

        if (adapter == null) {
            setStatus("Este aparelho não tem Bluetooth.");
            return;
        }

        if (!adapter.isEnabled()) {
            adapter.enable();
        }

        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        registerReceiver(receiver, f);

        openProxy();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (adapter == null) return;
        try {
            unregisterReceiver(receiver);
        } catch (Exception ignored) {
        }
        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
        } catch (Exception ignored) {
        }
        if (a2dp != null) {
            adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp);
            a2dp = null;
        }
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
        title.setText("Bluetooth");
        title.setTextSize(26);
        title.setTextColor(Color.WHITE);
        title.setPadding(0, 0, 0, dp(10));
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(COLOR_MUTED);
        status.setPadding(0, 0, 0, dp(6));
        status.setVisibility(View.GONE);
        root.addView(status);

        listAdapter = new DeviceAdapter();
        list = new ListView(this);
        list.setAdapter(listAdapter);
        list.setSelector(new ColorDrawable(Color.argb(110, 33, 150, 243)));
        list.setDivider(new ColorDrawable(Color.argb(40, 255, 255, 255)));
        list.setDividerHeight(1);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < items.size()) {
                    onDeviceClick(items.get(position));
                } else if (position - items.size() == ACTION_SCAN) {
                    startScan();
                } else {
                    openAmazonBluetooth();
                }
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= items.size()) return false;
                showMenu(items.get(position));
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView hint = new TextView(this);
        hint.setText("OK: conectar / desconectar / parear   |   Segurar OK ou botão Menu: mais opções");
        hint.setTextSize(12);
        hint.setTextColor(Color.rgb(120, 130, 145));
        hint.setPadding(0, dp(6), 0, 0);
        root.addView(hint);

        setContentView(root);
        list.requestFocus();
    }

    private void setStatus(String text) {
        if (text == null || text.isEmpty()) {
            status.setVisibility(View.GONE);
        } else {
            status.setText(text);
            status.setVisibility(View.VISIBLE);
        }
    }

    private class DeviceAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size() + ACTION_COUNT;
        }

        @Override
        public Object getItem(int position) {
            return position < items.size() ? items.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (position >= items.size()) {
                return actionRow(position - items.size());
            }
            return deviceRow(items.get(position));
        }
    }

    private LinearLayout baseRow(int iconRes, int iconColor, String label, int topPadding) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(6) + topPadding, dp(16), dp(6));
        row.setMinimumHeight(dp(44) + topPadding);

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setColorFilter(iconColor);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(24), dp(24));
        ilp.rightMargin = dp(14);
        row.addView(icon, ilp);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(17);
        name.setTextColor(Color.WHITE);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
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
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(12);
        row.addView(chip, clp);
    }

    private View deviceRow(BluetoothDevice d) {
        boolean connected = isConnected(d);
        LinearLayout row = baseRow(iconFor(d),
                connected ? COLOR_GREEN_TEXT : Color.WHITE, displayName(d), 0);

        int bs = d.getBondState();
        if (connected) {
            addChip(row, "Conectado", COLOR_GREEN);
        } else if (bs == BluetoothDevice.BOND_BONDING) {
            addChip(row, "Pareando…", COLOR_ORANGE);
        } else if (bs == BluetoothDevice.BOND_BONDED) {
            addChip(row, "Pareado", Color.argb(70, 255, 255, 255));
        } else {
            addChip(row, "Disponível", COLOR_BLUE);
        }
        return row;
    }

    private View actionRow(int action) {
        if (action == ACTION_SCAN) {
            LinearLayout row = baseRow(R.drawable.ic_search, COLOR_ACTION,
                    "Buscar novos aparelhos", dp(14));
            if (scanning) addChip(row, "Buscando…", COLOR_ORANGE);
            return row;
        }
        return baseRow(R.drawable.ic_settings, COLOR_ACTION, "Bluetooth da Amazon", 0);
    }

    // ---------------------------------------------------------------- estado dos aparelhos

    private String displayName(BluetoothDevice d) {
        String n = d.getName();
        return (n == null || n.isEmpty()) ? d.getAddress() : n;
    }

    private boolean isConnected(BluetoothDevice d) {
        return a2dp != null && a2dp.getConnectedDevices().contains(d);
    }

    private boolean isAmazonRemote(BluetoothDevice d) {
        String n = displayName(d).toLowerCase();
        return n.contains("fire tv remote") || n.startsWith("amazon");
    }

    /** 0 = conectado, 1 = pareado, 2 = disponível (busca), 3 = controles da Amazon. */
    private int rank(BluetoothDevice d) {
        if (isConnected(d)) return 0;
        if (isAmazonRemote(d)) return 3;
        if (d.getBondState() == BluetoothDevice.BOND_BONDED) return 1;
        return 2;
    }

    private int iconFor(BluetoothDevice d) {
        if (isAmazonRemote(d)) return R.drawable.ic_remote;

        BluetoothClass c = d.getBluetoothClass();
        if (c != null) {
            int dev = c.getDeviceClass();
            switch (dev) {
                case BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET:
                case BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE:
                case BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES:
                    return R.drawable.ic_headphones;
                case BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER:
                case BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO:
                case BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO:
                case BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO:
                    return R.drawable.ic_speaker;
                case BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR:
                case BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER:
                case BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX:
                    return R.drawable.ic_tv;
                default:
                    break;
            }
            int kb = BluetoothClass.Device.PERIPHERAL_KEYBOARD;
            switch (c.getMajorDeviceClass()) {
                case BluetoothClass.Device.Major.PERIPHERAL:
                    return (dev & kb) == kb ? R.drawable.ic_keyboard : R.drawable.ic_remote;
                case BluetoothClass.Device.Major.PHONE:
                    return R.drawable.ic_phone;
                case BluetoothClass.Device.Major.COMPUTER:
                    return R.drawable.ic_tv;
                default:
                    break;
            }
        }

        String n = displayName(d).toLowerCase();
        if (n.contains("tv") || n.contains("crystal") || n.contains("uhd")) return R.drawable.ic_tv;
        if (n.contains("kit") || n.contains("speaker") || n.contains("soundbar")
                || n.contains("groove") || n.contains("box")) return R.drawable.ic_speaker;
        return R.drawable.ic_bluetooth;
    }

    private void refresh() {
        // lembra onde estava o foco para mantê-lo quando a lista for reordenada
        BluetoothDevice selected = null;
        int selectedAction = -1;
        if (list != null) {
            int p = list.getSelectedItemPosition();
            if (p >= 0 && p < items.size()) {
                selected = items.get(p);
            } else if (p >= items.size() && p < items.size() + ACTION_COUNT) {
                selectedAction = p - items.size();
            }
        }

        items.clear();
        if (adapter != null && adapter.isEnabled()) {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) items.addAll(bonded);
            for (BluetoothDevice d : found) {
                if (d.getBondState() != BluetoothDevice.BOND_BONDED && !items.contains(d)) {
                    items.add(d);
                }
            }
            Collections.sort(items, new Comparator<BluetoothDevice>() {
                @Override
                public int compare(BluetoothDevice a, BluetoothDevice b) {
                    int ra = rank(a);
                    int rb = rank(b);
                    if (ra != rb) return ra < rb ? -1 : 1;
                    return displayName(a).compareToIgnoreCase(displayName(b));
                }
            });
        }
        if (listAdapter != null) listAdapter.notifyDataSetChanged();

        if (list != null) {
            if (selected != null) {
                int i = items.indexOf(selected);
                if (i >= 0) list.setSelection(i);
            } else if (selectedAction >= 0) {
                list.setSelection(items.size() + selectedAction);
            }
        }
    }

    // ---------------------------------------------------------------- ações

    private void openProxy() {
        adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile == BluetoothProfile.A2DP) {
                    a2dp = (BluetoothA2dp) proxy;
                    refresh();
                }
            }

            @Override
            public void onServiceDisconnected(int profile) {
                if (profile == BluetoothProfile.A2DP) {
                    a2dp = null;
                    refresh();
                }
            }
        }, BluetoothProfile.A2DP);
    }

    private void onDeviceClick(BluetoothDevice d) {
        int bs = d.getBondState();
        if (bs == BluetoothDevice.BOND_BONDED) {
            toggleConnect(d);
        } else if (bs == BluetoothDevice.BOND_NONE) {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
            toast("Pareando com " + displayName(d) + "…");
            if (!d.createBond()) toast("Não consegui iniciar o pareamento.");
        }
    }

    private void toggleConnect(BluetoothDevice d) {
        if (a2dp == null) {
            toast("O perfil de áudio ainda está carregando, tente de novo.");
            return;
        }
        boolean connected = isConnected(d);
        boolean ok = callA2dp(connected ? "disconnect" : "connect", d);
        if (ok) {
            toast((connected ? "Desconectando " : "Conectando a ") + displayName(d) + "…");
        } else {
            toast("O Fire OS bloqueou essa chamada. Tente \"Bluetooth da Amazon\", no fim da lista.");
        }
    }

    /** BluetoothA2dp.connect/disconnect são ocultos (@hide), mas ainda acessíveis no Android 9. */
    private boolean callA2dp(String method, BluetoothDevice d) {
        try {
            Method m = BluetoothA2dp.class.getDeclaredMethod(method, BluetoothDevice.class);
            m.setAccessible(true);
            Object r = m.invoke(a2dp, d);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean removeBond(BluetoothDevice d) {
        try {
            Method m = BluetoothDevice.class.getDeclaredMethod("removeBond");
            m.setAccessible(true);
            Object r = m.invoke(d);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    private void showMenu(final BluetoothDevice d) {
        final boolean bonded = d.getBondState() == BluetoothDevice.BOND_BONDED;
        final String[] options;
        if (bonded) {
            options = new String[]{isConnected(d) ? "Desconectar" : "Conectar", "Esquecer aparelho"};
        } else {
            options = new String[]{"Parear"};
        }
        new AlertDialog.Builder(this)
                .setTitle(displayName(d))
                .setItems(options, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (which == 0) {
                            onDeviceClick(d);
                        } else if (removeBond(d)) {
                            toast("Aparelho esquecido.");
                        } else {
                            toast("Não consegui esquecer o aparelho.");
                        }
                    }
                })
                .show();
    }

    private void startScan() {
        if (adapter == null) return;
        if (adapter.isDiscovering()) {
            adapter.cancelDiscovery();
            return;
        }
        if (!adapter.isEnabled()) {
            adapter.enable();
            toast("Ligando o Bluetooth… tente buscar de novo em instantes.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION);
            return;
        }
        found.clear();
        refresh();
        if (!adapter.startDiscovery()) {
            setStatus("Não consegui iniciar a busca.");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_LOCATION) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            startScan();
        } else {
            setStatus("Sem permissão de localização o Android não deixa buscar aparelhos novos.");
        }
    }

    // ---------------------------------------------------------------- tela de Bluetooth da Amazon

    /** Telas de Bluetooth exportadas pelos pacotes de configurações/launcher da Amazon neste aparelho. */
    private List<ComponentName> findAmazonBluetoothActivities() {
        List<ComponentName> out = new ArrayList<>();
        PackageManager pm = getPackageManager();
        for (PackageInfo base : pm.getInstalledPackages(0)) {
            String pkg = base.packageName;
            if (!pkg.startsWith("com.amazon.")) continue;
            if (!pkg.contains("settings") && !pkg.contains("launcher")) continue;
            try {
                PackageInfo full = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
                if (full.activities == null) continue;
                for (ActivityInfo ai : full.activities) {
                    if (ai.exported && ai.name.toLowerCase().contains("bluetooth")) {
                        out.add(new ComponentName(ai.packageName, ai.name));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private void openAmazonBluetooth() {
        List<Intent> tries = new ArrayList<>();
        List<String> labels = new ArrayList<>();

        if (!AMAZON_BT_PACKAGE.isEmpty() && !AMAZON_BT_CLASS.isEmpty()) {
            tries.add(new Intent(Intent.ACTION_MAIN)
                    .setComponent(new ComponentName(AMAZON_BT_PACKAGE, AMAZON_BT_CLASS)));
            labels.add(AMAZON_BT_CLASS);
        }
        for (ComponentName cn : findAmazonBluetoothActivities()) {
            tries.add(new Intent(Intent.ACTION_MAIN).setComponent(cn));
            labels.add(cn.getPackageName() + "/" + cn.getShortClassName());
        }
        // Configurações gerais da Amazon: melhor que cair na tela inicial.
        tries.add(new Intent(Intent.ACTION_MAIN)
                .setComponent(new ComponentName("com.amazon.tv.launcher",
                        "com.amazon.tv.launcher.ui.SettingsActivity")));
        labels.add("com.amazon.tv.launcher/.ui.SettingsActivity");
        tries.add(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        labels.add("ação BLUETOOTH_SETTINGS");
        tries.add(new Intent(Settings.ACTION_SETTINGS));
        labels.add("ação SETTINGS");

        for (int i = 0; i < tries.size(); i++) {
            try {
                startActivity(tries.get(i));
                toast("Abrindo: " + labels.get(i));
                return;
            } catch (Exception ignored) {
            }
        }
        toast("Não achei nenhuma tela de configurações para abrir.");
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            int p = list.getSelectedItemPosition();
            if (p >= 0 && p < items.size()) {
                showMenu(items.get(p));
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- eventos do sistema

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);

            if (BluetoothDevice.ACTION_FOUND.equals(a)
                    || BluetoothDevice.ACTION_NAME_CHANGED.equals(a)) {
                if (d != null && d.getName() != null) found.add(d);
                refresh();

            } else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(a)) {
                scanning = true;
                setStatus("Procurando aparelhos… (coloque o fone em modo de pareamento)");
                refresh();

            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(a)) {
                scanning = false;
                setStatus(found.isEmpty()
                        ? "Nada encontrado. Coloque o aparelho em modo de pareamento e busque de novo."
                        : "");
                refresh();

            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a)) {
                int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                if (d != null && state == BluetoothDevice.BOND_BONDED) {
                    found.remove(d);
                    toast("Pareado com " + displayName(d));
                }
                refresh();

            } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(a)) {
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (d != null && state == BluetoothProfile.STATE_CONNECTED) {
                    toast("Conectado: " + displayName(d));
                } else if (d != null && state == BluetoothProfile.STATE_DISCONNECTED) {
                    toast("Desconectado: " + displayName(d));
                }
                refresh();

            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (state == BluetoothAdapter.STATE_ON && a2dp == null) openProxy();
                refresh();
            }
        }
    };
}
