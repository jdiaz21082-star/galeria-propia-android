package com.galeria.propia;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.RemoteException;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaScannerConnection;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/**
 * Herramienta aislada para localizar y, solo con confirmación, retirar archivos .nomedia.
 * Nunca modifica archivos multimedia. La búsqueda se ejecuta como usuario shell de Shizuku.
 */
public class NomediaRecoveryActivity extends Activity {
    private static final int REQUEST_SHIZUKU = 7301;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<String> candidates = new ArrayList<>();
    private final List<CheckBox> checks = new ArrayList<>();
    private LinearLayout list;
    private TextView status;
    private Button scanButton, deleteButton;
    private boolean scanning = false;
    private INomediaService remote;
    private boolean serviceBound = false;
    private Shizuku.UserServiceArgs serviceArgs;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            remote = INomediaService.Stub.asInterface(binder);
            serviceBound = true;
            runOnUiThread(() -> { setStatus("Servicio avanzado conectado. Preparando análisis…"); startScan(); });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            remote = null; serviceBound = false;
            runOnUiThread(() -> setStatus("Se perdió la conexión con el servicio Shizuku."));
        }
    };

    private final Shizuku.OnRequestPermissionResultListener permissionListener = (requestCode, grantResult) -> {
        if (requestCode == REQUEST_SHIZUKU) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) connectUserService();
            else setStatus("No se concedió permiso de Shizuku. No se realizó ningún cambio.");
        }
    };
    private final Shizuku.OnBinderReceivedListener binderReceivedListener = this::updateConnection;
    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> runOnUiThread(() -> {
        setStatus("Shizuku se desconectó. No se realizarán operaciones.");
        setBusy(false);
    });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        buildScreen();
        Shizuku.addRequestPermissionResultListener(permissionListener);
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
        Shizuku.addBinderDeadListener(binderDeadListener);
        updateConnection();
    }

    @Override protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener);
        Shizuku.removeBinderReceivedListener(binderReceivedListener);
        Shizuku.removeBinderDeadListener(binderDeadListener);
        worker.shutdownNow();
        if (serviceBound && serviceArgs != null) {
            try { Shizuku.unbindUserService(serviceArgs, serviceConnection, true); } catch (Exception ignored) { }
        }
        super.onDestroy();
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(18, 18, 18, 18);
        root.setBackgroundColor(Color.BLACK);

        TextView heading = label("Recuperación avanzada", 23, Color.WHITE);
        root.addView(heading);
        TextView intro = label("Busca archivos .nomedia en el almacenamiento compartido accesible por Shizuku. El análisis no borra ni modifica nada. Revisa las rutas antes de seleccionar archivos para eliminar.", 14, 0xffcccccc);
        intro.setPadding(0, 10, 0, 14);
        root.addView(intro);

        status = label("Comprobando conexión con Shizuku…", 14, 0xff80cbc4);
        status.setPadding(0, 8, 0, 12);
        root.addView(status);

        scanButton = new Button(this);
        scanButton.setText("Buscar archivos .nomedia");
        scanButton.setOnClickListener(v -> requestAccessAndScan());
        root.addView(scanButton);

        deleteButton = new Button(this);
        deleteButton.setText("Eliminar seleccionados");
        deleteButton.setEnabled(false);
        deleteButton.setOnClickListener(v -> confirmDelete());
        root.addView(deleteButton);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 12, 0, 24);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private TextView label(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private void updateConnection() {
        runOnUiThread(() -> {
            if (!Shizuku.pingBinder()) {
                setStatus("Shizuku no está iniciado. Abre Shizuku, inicia el servicio y vuelve aquí.");
                return;
            }
            int uid = Shizuku.getUid();
            setStatus("Shizuku conectado · modo " + (uid == 0 ? "root" : "ADB/shell") +
                    (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ? " · autorizado" : " · falta autorizar Galería Propia"));
        });
    }

    private void requestAccessAndScan() {
        if (!Shizuku.pingBinder()) {
            updateConnection();
            Intent launch = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (launch != null) startActivity(launch);
            return;
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            try {
                Shizuku.requestPermission(REQUEST_SHIZUKU);
            } catch (Exception e) {
                setStatus("No se pudo solicitar autorización a Shizuku: " + e.getMessage());
            }
            return;
        }
        connectUserService();
    }

    private void connectUserService() {
        if (remote != null) { startScan(); return; }
        if (serviceBound) return;
        try {
            serviceArgs = new Shizuku.UserServiceArgs(new ComponentName(this, NomediaUserService.class))
                    .tag("galeria-propia-nomedia").version(1).daemon(false).processNameSuffix("nomedia");
            Shizuku.bindUserService(serviceArgs, serviceConnection);
            setStatus("Conectando el servicio seguro de análisis…");
        } catch (Exception e) {
            setStatus("No se pudo iniciar el servicio Shizuku: " + e.getMessage());
        }
    }

    private void startScan() {
        if (scanning) return;
        scanning = true;
        setBusy(true);
        setStatus("Buscando .nomedia en almacenamiento interno y unidades externas accesibles…");
        worker.execute(() -> {
            try {
                INomediaService api = remote;
                if (api == null) throw new IllegalStateException("El servicio Shizuku no está conectado");
                String[] found = api.findNomedia();
                ArrayList<String> result = new ArrayList<>();
                if (found != null) java.util.Collections.addAll(result, found);
                runOnUiThread(() -> {
                    candidates.clear();
                    candidates.addAll(result);
                    renderResults();
                    scanning = false;
                    setBusy(false);
                    setStatus("Análisis terminado: " + result.size() + " archivo(s) .nomedia encontrados." +
                            (exit == 0 ? "" : " Algunas ubicaciones pudieron estar restringidas."));
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    scanning = false;
                    setBusy(false);
                    setStatus("No se pudo completar la búsqueda: " + e.getClass().getSimpleName() + " · " + e.getMessage());
                });
            }
        });
    }

    private void renderResults() {
        list.removeAllViews();
        checks.clear();
        if (candidates.isEmpty()) {
            list.addView(label("No se encontraron archivos .nomedia en las ubicaciones accesibles.", 14, Color.WHITE));
            deleteButton.setEnabled(false);
            return;
        }
        TextView note = label("No hay elementos preseleccionados. Marca únicamente los que hayas revisado.", 13, 0xffffcc80);
        note.setPadding(0, 0, 0, 10);
        list.addView(note);
        for (String path : candidates) {
            CheckBox check = new CheckBox(this);
            check.setText(path);
            check.setTextColor(Color.WHITE);
            check.setTextSize(12);
            check.setButtonTintList(android.content.res.ColorStateList.valueOf(0xff80cbc4));
            check.setPadding(0, 6, 0, 6);
            check.setOnCheckedChangeListener((button, checked) -> updateDeleteButton());
            checks.add(check);
            list.addView(check);
            View divider = new View(this);
            divider.setBackgroundColor(0xff333333);
            list.addView(divider, new LinearLayout.LayoutParams(-1, 1));
        }
        updateDeleteButton();
    }

    private void updateDeleteButton() {
        boolean any = false;
        for (CheckBox c : checks) if (c.isChecked()) { any = true; break; }
        deleteButton.setEnabled(any && !scanning);
    }

    private void confirmDelete() {
        ArrayList<String> selected = new ArrayList<>();
        for (int i = 0; i < checks.size(); i++) if (checks.get(i).isChecked()) selected.add(candidates.get(i));
        if (selected.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle("Confirmar eliminación")
                .setMessage("Se eliminarán únicamente " + selected.size() + " archivo(s) .nomedia seleccionados. No se eliminarán fotografías, videos ni carpetas. Esta acción no se puede deshacer. ¿Continuar?")
                .setPositiveButton("Eliminar seleccionados", (d, w) -> deleteSelected(selected))
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void deleteSelected(ArrayList<String> selected) {
        setBusy(true);
        setStatus("Eliminando únicamente los .nomedia seleccionados…");
        worker.execute(() -> {
            ArrayList<String> removed = new ArrayList<>();
            ArrayList<String> failed = new ArrayList<>();
            try {
                INomediaService api = remote;
                if (api == null) throw new IllegalStateException("El servicio Shizuku no está conectado");
                String[] removedPaths = api.deleteNomedia(selected.toArray(new String[0]));
                if (removedPaths != null) java.util.Collections.addAll(removed, removedPaths);
                for (String path : selected) if (!removed.contains(path)) failed.add(path);
            } catch (Exception e) {
                failed.addAll(selected);
            }
            ArrayList<String> folders = new ArrayList<>();
            for (String path : removed) {
                int slash = path.lastIndexOf('/');
                if (slash > 0) folders.add(path.substring(0, slash));
            }
            LinkedHashSet<String> media = new LinkedHashSet<>();
            try {
                INomediaService api = remote;
                if (api != null) {
                    String[] dirs = folders.toArray(new String[0]);
                    int offset = 0;
                    while (true) {
                        String[] page = api.findMediaFiles(dirs, offset, 200);
                        if (page == null || page.length == 0) break;
                        java.util.Collections.addAll(media, page);
                        offset += page.length;
                        if (page.length < 200) break;
                    }
                }
            } catch (Exception ignored) { }
            ArrayList<String> mediaPaths = new ArrayList<>(media);
            runOnUiThread(() -> {
                setStatus("Se eliminaron " + removed.size() + " .nomedia. Solicitando reindexación de " + mediaPaths.size() + " archivos multimedia…");
                if (mediaPaths.isEmpty()) finishDeletion(removed.size(), failed.size());
                else {
                    final int batchSize = 200;
                    final int batches = (mediaPaths.size() + batchSize - 1) / batchSize;
                    final int[] completed = {0};
                    for (int start = 0; start < mediaPaths.size(); start += batchSize) {
                        String[] batch = mediaPaths.subList(start, Math.min(start + batchSize, mediaPaths.size())).toArray(new String[0]);
                        MediaScannerConnection.scanFile(this, batch, null, (path, uri) -> {
                            synchronized (completed) {
                                completed[0]++;
                                if (completed[0] == batches) runOnUiThread(() -> finishDeletion(removed.size(), failed.size()));
                            }
                        });
                    }
                }
            });
        });
    }

    private void finishDeletion(int removed, int failed) {
        setBusy(false);
        setStatus("Proceso terminado. .nomedia eliminados: " + removed + " · fallidos: " + failed +
                ". Se solicitó a Android actualizar el índice multimedia. Regresando a la galería…");
        Toast.makeText(this, "Recuperación completada. Actualizando biblioteca.", Toast.LENGTH_LONG).show();
        setResult(RESULT_OK);
        new android.os.Handler(getMainLooper()).postDelayed(this::finish, 1200);
    }

    private void setBusy(boolean busy) {
        scanButton.setEnabled(!busy);
        deleteButton.setEnabled(!busy && hasChecked());
    }

    private boolean hasChecked() {
        for (CheckBox c : checks) if (c.isChecked()) return true;
        return false;
    }

    private void setStatus(String message) {
        if (status != null) status.setText(message);
    }
}
