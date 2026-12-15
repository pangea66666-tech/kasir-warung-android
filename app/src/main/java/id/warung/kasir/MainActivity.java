package id.warung.kasir;

import android.Manifest;
import android.app.Activity;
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
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private WebView web;
    private BluetoothAdapter adapter;
    private BluetoothSocket classicSocket;
    private OutputStream classicOut;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic bleCharacteristic;
    private BluetoothLeScanner scanner;
    private final Map<String, BluetoothDevice> scanResults = new LinkedHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BluetoothManager manager = (BluetoothManager)getSystemService(BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new PrinterBridge(), "AndroidPrinter");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        requestBtPermissions();
    }

    private void requestBtPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            ArrayList<String> p = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) p.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) p.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (!p.isEmpty()) requestPermissions(p.toArray(new String[0]), 71);
        } else if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 71);
        }
    }

    private void js(String function, String jsonArg) {
        main.post(() -> { if (web != null) web.evaluateJavascript("window.NativePrinterCallbacks && window.NativePrinterCallbacks." + function + "(" + jsonArg + ")", null); });
    }
    private void status(String message, boolean connected) {
        try { js("status", "{" + "message:" + org.json.JSONObject.quote(message) + ",connected:" + connected + "}"); } catch (Exception ignored) {}
    }

    private class PrinterBridge {
        @JavascriptInterface public void getPairedDevices() {
            if (adapter == null) { js("classicDevices", "[]"); return; }
            try {
                ArrayList<Map<String,String>> list = new ArrayList<>();
                for (BluetoothDevice d : adapter.getBondedDevices()) {
                    HashMap<String,String> item = new HashMap<>();
                    item.put("name", safeName(d)); item.put("address", d.getAddress()); list.add(item);
                }
                org.json.JSONArray a = new org.json.JSONArray();
                for (Map<String,String> m : list) a.put(new org.json.JSONObject(m));
                js("classicDevices", a.toString());
            } catch (SecurityException e) { status("Izin Bluetooth belum diberikan", false); }
        }
        @JavascriptInterface public void connectClassic(String address) {
            io.execute(() -> {
                try {
                    closeClassic();
                    BluetoothDevice d = adapter.getRemoteDevice(address);
                    BluetoothSocket s = d.createRfcommSocketToServiceRecord(SPP_UUID);
                    s.connect(); classicSocket = s; classicOut = s.getOutputStream();
                    status("Terhubung Classic: " + safeName(d), true);
                } catch (Exception e) { closeClassic(); status("Classic gagal: " + e.getMessage(), false); }
            });
        }
        @JavascriptInterface public void scanBle() {
            try {
                if (adapter == null || !adapter.isEnabled()) { status("Aktifkan Bluetooth HP", false); return; }
                scanResults.clear(); scanner = adapter.getBluetoothLeScanner();
                if (scanner == null) { status("BLE tidak tersedia", false); return; }
                scanner.startScan(scanCallback);
                main.postDelayed(() -> {
                    try { scanner.stopScan(scanCallback); } catch (Exception ignored) {}
                    org.json.JSONArray a = new org.json.JSONArray();
                    for (BluetoothDevice d : scanResults.values()) {
                        try { org.json.JSONObject o = new org.json.JSONObject(); o.put("name", safeName(d)); o.put("address", d.getAddress()); a.put(o); } catch (Exception ignored) {}
                    }
                    js("bleDevices", a.toString());
                }, 9000);
                status("Mencari perangkat BLE selama 9 detik…", false);
            } catch (SecurityException e) { status("Izin BLE belum diberikan", false); }
        }
        @JavascriptInterface public void connectBle(String address, String serviceUuid, String characteristicUuid) {
            try {
                if (gatt != null) { gatt.disconnect(); gatt.close(); }
                BluetoothDevice d = adapter.getRemoteDevice(address);
                UUID su = UUID.fromString(serviceUuid), cu = UUID.fromString(characteristicUuid);
                gatt = d.connectGatt(MainActivity.this, false, new BluetoothGattCallback() {
                    @Override public void onConnectionStateChange(BluetoothGatt g, int st, int newState) {
                        if (st == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices();
                        else if (newState == BluetoothProfile.STATE_DISCONNECTED) { bleCharacteristic = null; status("BLE terputus", false); }
                    }
                    @Override public void onServicesDiscovered(BluetoothGatt g, int st) {
                        BluetoothGattService s = g.getService(su);
                        bleCharacteristic = s == null ? null : s.getCharacteristic(cu);
                        if (bleCharacteristic == null) { status("UUID layanan/karakteristik tidak cocok", false); return; }
                        status("Terhubung BLE: " + safeName(d), true);
                    }
                }, BluetoothDevice.TRANSPORT_LE);
            } catch (Exception e) { status("BLE gagal: " + e.getMessage(), false); }
        }
        @JavascriptInterface public void send(String mode, String base64) {
            io.execute(() -> {
                try {
                    byte[] data = Base64.decode(base64, Base64.DEFAULT);
                    if ("classic".equals(mode)) {
                        if (classicOut == null) throw new Exception("Printer Classic belum terhubung");
                        classicOut.write(data); classicOut.flush();
                    } else {
                        if (gatt == null || bleCharacteristic == null) throw new Exception("Printer BLE belum terhubung");
                        int props = bleCharacteristic.getProperties();
                        boolean noRsp = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 && (props & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0;
                        bleCharacteristic.setWriteType(noRsp ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                        for (int i = 0; i < data.length; i += 180) {
                            byte[] part = Arrays.copyOfRange(data, i, Math.min(data.length, i + 180));
                            bleCharacteristic.setValue(part);
                            if (!gatt.writeCharacteristic(bleCharacteristic)) throw new Exception("BLE menolak paket data");
                            Thread.sleep(noRsp ? 35 : 90);
                        }
                    }
                    js("printed", "true");
                } catch (Exception e) { js("printError", org.json.JSONObject.quote(e.getMessage() == null ? "Gagal mencetak" : e.getMessage())); }
            });
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) { BluetoothDevice d = result.getDevice(); scanResults.put(d.getAddress(), d); }
        @Override public void onScanFailed(int errorCode) { status("Scan BLE gagal: " + errorCode, false); }
    };
    private String safeName(BluetoothDevice d) { try { return d.getName() == null ? "Printer Bluetooth" : d.getName(); } catch (Exception e) { return "Printer Bluetooth"; } }
    private void closeClassic() { try { if (classicOut != null) classicOut.close(); } catch (Exception ignored) {} try { if (classicSocket != null) classicSocket.close(); } catch (Exception ignored) {} classicOut = null; classicSocket = null; }
    @Override protected void onDestroy() { closeClassic(); try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {} io.shutdownNow(); super.onDestroy(); }
}
