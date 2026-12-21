package br.firebt.bluetooth;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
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
 */
public class MainActivity extends Activity {

    private static final int REQ_LOCATION = 1;

    private BluetoothAdapter adapter;
    private BluetoothA2dp a2dp;

    private final List<BluetoothDevice> items = new ArrayList<>();
    private final Set<BluetoothDevice> found = new LinkedHashSet<>();

    private DeviceAdapter listAdapter;
    private ListView list;
    private TextView status;
    private Button scanButton;

    // ---------------------------------------------------------------- ciclo de vida

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        adapter = BluetoothAdapter.getDefaultAdapter();
        buildUi();

        if (adapter == null) {
            status.setText("Este aparelho não tem Bluetooth.");
            scanButton.setEnabled(false);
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
        root.setPadding(dp(48), dp(32), dp(48), dp(24));
        root.setBackgroundColor(Color.rgb(18, 22, 30));

        TextView title = new TextView(this);
        title.setText("Bluetooth");
        title.setTextSize(30);
        title.setTextColor(Color.WHITE);
        root.addView(title);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(16), 0, dp(8));

        scanButton = new Button(this);
        scanButton.setText("Buscar novos");
        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        });
        row.addView(scanButton);

        Button amazon = new Button(this);
        amazon.setText("Bluetooth da Amazon");
        amazon.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSystemBluetooth();
            }
        });
        row.addView(amazon);
        root.addView(row);

        status = new TextView(this);
        status.setTextSize(16);
        status.setTextColor(Color.rgb(170, 180, 195));
        status.setPadding(0, 0, 0, dp(8));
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
                onDeviceClick(items.get(position));
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                showMenu(items.get(position));
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView hint = new TextView(this);
        hint.setText("OK: conectar / desconectar / parear   |   Segurar OK ou botão Menu: mais opções");
        hint.setTextSize(14);
        hint.setTextColor(Color.rgb(120, 130, 145));
        hint.setPadding(0, dp(8), 0, 0);
        root.addView(hint);

        setContentView(root);
    }

    private class DeviceAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            BluetoothDevice d = items.get(position);
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(16), dp(12), dp(16), dp(12));

            TextView name = new TextView(MainActivity.this);
            name.setText(displayName(d));
            name.setTextSize(22);
            name.setTextColor(Color.WHITE);
            box.addView(name);

            TextView sub = new TextView(MainActivity.this);
            sub.setText(subtitle(d));
            sub.setTextSize(15);
            sub.setTextColor(isConnected(d) ? Color.rgb(102, 217, 140) : Color.rgb(170, 180, 195));
            box.addView(sub);
            return box;
        }
    }

    // ---------------------------------------------------------------- estado dos aparelhos

    private String displayName(BluetoothDevice d) {
        String n = d.getName();
        return (n == null || n.isEmpty()) ? d.getAddress() : n;
    }

    private boolean isConnected(BluetoothDevice d) {
        return a2dp != null && a2dp.getConnectedDevices().contains(d);
    }

    private String subtitle(BluetoothDevice d) {
        int bs = d.getBondState();
        if (bs == BluetoothDevice.BOND_BONDING) return "Pareando…";
        if (bs == BluetoothDevice.BOND_BONDED) {
            return isConnected(d)
                    ? "● Conectado (áudio) — OK para desconectar"
                    : "Pareado — OK para conectar";
        }
        return "Disponível — OK para parear";
    }

    private void refresh() {
        items.clear();
        if (adapter != null && adapter.isEnabled()) {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            List<BluetoothDevice> sorted = new ArrayList<>();
            if (bonded != null) sorted.addAll(bonded);
            Collections.sort(sorted, new Comparator<BluetoothDevice>() {
                @Override
                public int compare(BluetoothDevice a, BluetoothDevice b) {
                    return displayName(a).compareToIgnoreCase(displayName(b));
                }
            });
            items.addAll(sorted);
            for (BluetoothDevice d : found) {
                if (d.getBondState() != BluetoothDevice.BOND_BONDED) items.add(d);
            }
        }
        if (listAdapter != null) listAdapter.notifyDataSetChanged();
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
            toast("O Fire OS bloqueou essa chamada. Tente o botão \"Bluetooth da Amazon\".");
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
        if (adapter.isDiscovering()) adapter.cancelDiscovery();
        found.clear();
        refresh();
        if (!adapter.startDiscovery()) {
            status.setText("Não consegui iniciar a busca.");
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
            status.setText("Sem permissão de localização o Android não deixa buscar aparelhos novos.");
        }
    }

    /** Plano B: tenta abrir a tela de Bluetooth do sistema, em cascata. */
    private void openSystemBluetooth() {
        String[] actions = {Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_SETTINGS};
        for (String action : actions) {
            try {
                startActivity(new Intent(action));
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
                scanButton.setText("Buscando…");
                status.setText("Procurando aparelhos… (coloque o fone em modo de pareamento)");

            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(a)) {
                scanButton.setText("Buscar novos");
                status.setText(found.isEmpty()
                        ? "Nada encontrado. Coloque o aparelho em modo de pareamento e busque de novo."
                        : "Busca concluída.");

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
