package id.warung.kasir;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.webkit.ValueCallback;
import android.widget.Toast;
import java.io.OutputStream;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private WebView web;
    private ValueCallback<Uri[]> picker;
    private String backupData;
    private BluetoothAdapter adapter;
    private BluetoothSocket socket;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writer;
    private String connected = "";
    private volatile int mtu = 23, writeStatus;
    private final Semaphore ready = new Semaphore(0), written = new Semaphore(0);
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> seen = new HashSet<>();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BluetoothManager m = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        adapter = m == null ? null : m.getAdapter();
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                String[] types = p.getAcceptTypes();
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE);
                i.setType(types.length > 0 && types[0].startsWith("image") ? "image/*" : "*/*");
                try { startActivityForResult(i, 2); }
                catch (Exception e) { picker = null; return false; }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "AndroidPrinter");
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.addView(web);
        setContentView(root);
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 31) requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}, 1);
        else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 1);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        if (req == 2 && picker != null) {
            picker.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            picker = null;
        }
        if (req == 3 && result == RESULT_OK && data != null && backupData != null) {
            try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                out.write(backupData.getBytes("UTF-8"));
                Toast.makeText(this, "Backup tersimpan", Toast.LENGTH_LONG).show();
            } catch (Exception e) { Toast.makeText(this, "Backup gagal", Toast.LENGTH_LONG).show(); }
        }
    }

    private void js(String code) { main.post(() -> web.evaluateJavascript(code, null)); }
    private static String q(String s) { return JSONObject.quote(s == null ? "" : s); }

    private void found(BluetoothDevice d) {
        try {
            if (d.getName() == null) return;
            synchronized (seen) { if (!seen.add(d.getAddress())) return; }
            String mode = d.getType() == BluetoothDevice.DEVICE_TYPE_LE ? "ble" : "auto";
            js("onDevice(" + q(d.getName()) + "," + q(d.getAddress()) + "," + q(mode) + ")");
        } catch (SecurityException ignored) {}
    }

    private final ScanCallback scan = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) { found(r.getDevice()); }
    };

    private class Bridge {
        @JavascriptInterface public void saveBackup(String json) {
            main.post(() -> {
                backupData = json;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/json");
                i.putExtra(Intent.EXTRA_TITLE, "backup-kasir-" + System.currentTimeMillis() + ".json");
                startActivityForResult(i, 3);
            });
        }

        @JavascriptInterface public void findPrinters() {
            main.post(() -> {
                try {
                    if (adapter == null || !adapter.isEnabled()) { js("onError('Aktifkan Bluetooth HP dulu')"); return; }
                    synchronized (seen) { seen.clear(); }
                    for (BluetoothDevice d : adapter.getBondedDevices()) found(d);
                    BluetoothLeScanner s = adapter.getBluetoothLeScanner();
                    if (s == null) return;
                    s.startScan(scan);
                    main.postDelayed(() -> { try { s.stopScan(scan); } catch (Exception ignored) {} }, 8000);
                } catch (SecurityException e) { js("onError('Izinkan akses Bluetooth di Setelan aplikasi')"); }
            });
        }

        @JavascriptInterface public void print(String mode, String address, String base64) {
            io.execute(() -> {
                try {
                    byte[] data = Base64.decode(base64, Base64.DEFAULT);
                    String used;
                    try { used = connect(mode, address); send(data); }
                    catch (Exception first) { close(); used = connect(mode, address); send(data); }
                    js("onPrinted(" + q(used) + ")");
                } catch (Exception e) { close(); js("onError(" + q("Gagal cetak. Cek printer nyala dan dekat. " + e.getMessage()) + ")"); }
            });
        }
    }

    // Mengembalikan jenis koneksi yang berhasil: "classic" atau "ble"
    private String connect(String mode, String address) throws Exception {
        if (connected.equals(address)) return socket != null ? "classic" : "ble";
        close();
        BluetoothDevice d = adapter.getRemoteDevice(address);
        if (!mode.equals("ble")) {
            try {
                socket = d.createRfcommSocketToServiceRecord(SPP);
                socket.connect();
                connected = address;
                return "classic";
            } catch (IOException e) {
                close();
                if (mode.equals("classic")) throw e;
            }
        }
        ready.drainPermits();
        mtu = 23;
        gatt = d.connectGatt(this, false, new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt g, int st, int state) {
                if (state == BluetoothProfile.STATE_CONNECTED) { if (!g.requestMtu(185)) g.discoverServices(); }
                else if (state == BluetoothProfile.STATE_DISCONNECTED) ready.release();
            }
            @Override public void onMtuChanged(BluetoothGatt g, int size, int st) {
                if (st == BluetoothGatt.GATT_SUCCESS) mtu = size;
                g.discoverServices();
            }
            @Override public void onServicesDiscovered(BluetoothGatt g, int st) {
                writer = findWriter(g);
                ready.release();
            }
            @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
                writeStatus = st;
                written.release();
            }
        }, BluetoothDevice.TRANSPORT_LE);
        if (!ready.tryAcquire(12, TimeUnit.SECONDS) || writer == null) throw new IOException("Printer BLE tidak tersambung");
        connected = address;
        return "ble";
    }

    private BluetoothGattCharacteristic findWriter(BluetoothGatt g) {
        BluetoothGattCharacteristic fallback = null;
        for (BluetoothGattService s : g.getServices()) {
            String id = s.getUuid().toString();
            if (id.startsWith("00001800") || id.startsWith("00001801")) continue;
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                if ((c.getProperties() & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) == 0) continue;
                if (id.startsWith("000018f0") || id.startsWith("0000ff00") || id.startsWith("0000ffe0") || id.startsWith("49535343")) return c;
                if (fallback == null) fallback = c;
            }
        }
        return fallback;
    }

    private void send(byte[] data) throws Exception {
        if (socket != null) {
            socket.getOutputStream().write(data);
            socket.getOutputStream().flush();
            return;
        }
        boolean noReply = (writer.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0;
        writer.setWriteType(noReply ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        int size = Math.max(20, mtu - 3);
        for (int i = 0; i < data.length; i += size) {
            writer.setValue(Arrays.copyOfRange(data, i, Math.min(data.length, i + size)));
            written.drainPermits();
            if (!gatt.writeCharacteristic(writer) || !written.tryAcquire(3, TimeUnit.SECONDS) || writeStatus != BluetoothGatt.GATT_SUCCESS)
                throw new IOException("Kirim BLE gagal");
            if (noReply) Thread.sleep(35);
        }
    }

    private void close() {
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        socket = null; gatt = null; writer = null; connected = "";
    }

    @Override protected void onDestroy() { close(); io.shutdownNow(); super.onDestroy(); }
}
