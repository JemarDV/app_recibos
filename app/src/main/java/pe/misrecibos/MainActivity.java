package pe.misrecibos;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.Base64;
import android.webkit.*;
import android.widget.FrameLayout;
import org.json.*;
import java.io.*;
import java.util.UUID;

public class MainActivity extends Activity {
    private WebView web;
    private boolean ready;
    private ValueCallback<Uri[]> chooser;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        FrameLayout root = new FrameLayout(this);
        root.addView(web);
        root.setFitsSystemWindows(true);
        setContentView(root);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) { ready = true; receive(getIntent()); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                startActivityForResult(i, 1);
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 2);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code == 1 && chooser != null) {
            chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            chooser = null;
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { js("printers()"); }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); if (ready) receive(i); }

    private void receive(Intent i) {
        if (i == null) return;
        Uri uri = Intent.ACTION_VIEW.equals(i.getAction()) ? i.getData()
                : Intent.ACTION_SEND.equals(i.getAction()) ? (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM) : null;
        if (uri == null) return;
        setIntent(new Intent());
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > 5_000_000) throw new IOException("grande");
            }
            js("recibir('archivo'," + JSONObject.quote(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)) + ")");
        } catch (Exception e) {
            js("document.getElementById('msg').textContent='No se pudo abrir el archivo.'");
        }
    }

    private void js(String code) { runOnUiThread(() -> web.evaluateJavascript(code, null)); }

    class Bridge {
        @JavascriptInterface public String printers() {
            JSONArray list = new JSONArray();
            try {
                for (BluetoothDevice d : BluetoothAdapter.getDefaultAdapter().getBondedDevices())
                    list.put(new JSONObject().put("name", d.getName()).put("mac", d.getAddress()));
            } catch (Exception e) { /* sin permiso o sin Bluetooth */ }
            return list.toString();
        }

        @JavascriptInterface public void print(String mac, String dataUrl, int copies) {
            new Thread(() -> {
                try {
                    byte[] png = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT);
                    send(mac, BitmapFactory.decodeByteArray(png, 0, png.length), Math.max(1, Math.min(copies, 3)));
                    js("impreso(true,'Enviado a la impresora.')");
                } catch (SecurityException e) {
                    js("impreso(false,'Falta el permiso de dispositivos cercanos. Actívalo en Ajustes del celular.')");
                } catch (Exception e) {
                    js("impreso(false,'No se pudo imprimir. Revisa que la impresora esté encendida, emparejada y con papel.')");
                }
            }).start();
        }
    }

    private synchronized void send(String mac, Bitmap b, int copies) throws Exception {
        BluetoothDevice d = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac);
        try (BluetoothSocket s = d.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))) {
            s.connect();
            OutputStream o = s.getOutputStream();
            int w = b.getWidth(), bytes = (w + 7) / 8;
            for (int c = 0; c < copies; c++) {
                o.write(new byte[]{27, 64});
                for (int top = 0; top < b.getHeight(); top += 128) {
                    int h = Math.min(128, b.getHeight() - top);
                    o.write(new byte[]{29, 118, 48, 0, (byte) bytes, (byte) (bytes >> 8), (byte) h, (byte) (h >> 8)});
                    byte[] data = new byte[bytes * h];
                    for (int y = 0; y < h; y++)
                        for (int x = 0; x < w; x++) {
                            int p = b.getPixel(x, top + y);
                            if (Color.alpha(p) > 127 && Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p) < 1280)
                                data[y * bytes + x / 8] |= (byte) (0x80 >> (x % 8));
                        }
                    o.write(data);
                    o.flush();
                    Thread.sleep(30);
                }
                o.write(new byte[]{27, 100, 4, 29, 86, 66, 0});
                o.flush();
            }
            Thread.sleep(800);
        }
    }
}
