package com.galeria.propia;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.graphics.Color;
import android.os.Bundle;
import android.os.IBinder;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import rikka.shizuku.Shizuku;

/** Selector de DCIM mediante Shizuku: no depende del selector SAF de Xiaomi. */
public class DcimAuditActivity extends Activity {
    private static final int REQUEST_SHIZUKU=8102;
    private TextView status, report;
    private Button choose, scan, index;
    private INomediaService remote;
    private boolean bound=false, scanning=false, pickerOpen=false, auditComplete=false;
    private String dcimPath;
    private Shizuku.UserServiceArgs serviceArgs;
    private final ServiceConnection connection=new ServiceConnection(){
        @Override public void onServiceConnected(ComponentName n, IBinder b){
            remote=INomediaService.Stub.asInterface(b);bound=true;
            runOnUiThread(()->{status.setText("Shizuku conectado. Ya puedes seleccionar DCIM.");choose.setEnabled(true);showStorageRoots();});
        }
        @Override public void onServiceDisconnected(ComponentName n){remote=null;bound=false;runOnUiThread(()->{status.setText("Se perdió la conexión con Shizuku.");choose.setEnabled(false);scan.setEnabled(false);index.setEnabled(false);});}
    };
    private final Shizuku.OnRequestPermissionResultListener permissionListener=(code,result)->{
        if(code==REQUEST_SHIZUKU){if(result==PackageManager.PERMISSION_GRANTED)connectService();else runOnUiThread(()->status.setText("No se concedió permiso de Shizuku."));}
    };
    private final Shizuku.OnBinderReceivedListener binderListener=()->runOnUiThread(this::connectOrRequest);
    private final Shizuku.OnBinderDeadListener deadListener=()->runOnUiThread(()->{remote=null;bound=false;status.setText("Shizuku se desconectó.");choose.setEnabled(false);scan.setEnabled(false);index.setEnabled(false);});

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(Color.BLACK);getWindow().setNavigationBarColor(Color.BLACK);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(18,18,18,18);root.setBackgroundColor(Color.BLACK);
        TextView heading=new TextView(this);heading.setText("Auditoría de DCIM");heading.setTextSize(23);heading.setTextColor(Color.WHITE);root.addView(heading);
        TextView intro=new TextView(this);intro.setText("Primero conectamos Shizuku y después mostramos las carpetas que realmente puede leer. No se abrirá el administrador de archivos de Xiaomi. Solo se analizará DCIM y sus subcarpetas; no se modifica ningún archivo.");intro.setTextSize(14);intro.setTextColor(0xffcccccc);intro.setPadding(0,10,0,14);root.addView(intro);
        status=new TextView(this);status.setTextColor(0xff80cbc4);status.setTextSize(14);root.addView(status);
        choose=new Button(this);choose.setText("Seleccionar carpeta DCIM");choose.setEnabled(false);choose.setOnClickListener(v->showStorageRoots());root.addView(choose);
        scan=new Button(this);scan.setText("Analizar DCIM");scan.setEnabled(false);scan.setOnClickListener(v->startScan());root.addView(scan);
        index=new Button(this);index.setText("Reconstruir índice multimedia de DCIM");index.setEnabled(false);index.setOnClickListener(v->startIndexing());root.addView(index);
        ScrollView scroll=new ScrollView(this);report=new TextView(this);report.setTextColor(Color.WHITE);report.setTextSize(14);report.setTextIsSelectable(true);report.setPadding(0,14,0,20);scroll.addView(report);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        Shizuku.addRequestPermissionResultListener(permissionListener);Shizuku.addBinderReceivedListenerSticky(binderListener);Shizuku.addBinderDeadListener(deadListener);
        status.setText("Conectando con Shizuku…");connectOrRequest();
    }
    @Override protected void onDestroy(){
        Shizuku.removeRequestPermissionResultListener(permissionListener);Shizuku.removeBinderReceivedListener(binderListener);Shizuku.removeBinderDeadListener(deadListener);
        if(bound&&serviceArgs!=null)try{Shizuku.unbindUserService(serviceArgs,connection,true);}catch(Exception ignored){}
        super.onDestroy();
    }
    private void connectOrRequest(){
        if(!Shizuku.pingBinder()){status.setText("Abre Shizuku e inicia su servicio; después vuelve a esta pantalla.");return;}
        if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED){try{Shizuku.requestPermission(REQUEST_SHIZUKU);}catch(Exception e){status.setText("No se pudo solicitar permiso: "+e.getMessage());}return;}
        connectService();
    }
    private void connectService(){
        if(remote!=null){choose.setEnabled(true);if(dcimPath==null)showStorageRoots();return;}if(bound)return;
        try{serviceArgs=new Shizuku.UserServiceArgs(new ComponentName(this,NomediaUserService.class)).tag("galeria-propia-nomedia").version(3).daemon(false).processNameSuffix("dcimaudit");Shizuku.bindUserService(serviceArgs,connection);status.setText("Conectando con el servicio de carpetas…");}
        catch(Exception e){status.setText("No se pudo conectar con Shizuku: "+e.getMessage());}
    }
    private void showStorageRoots(){
        if(remote==null||pickerOpen)return;pickerOpen=true;status.setText("Consultando unidades de almacenamiento…");
        new Thread(()->{try{String[] roots=remote.getStorageRoots();runOnUiThread(()->{
            pickerOpen=false;if(roots==null||roots.length==0){status.setText("Shizuku no encontró unidades accesibles en /storage.");return;}
            String[] labels=new String[roots.length];for(int i=0;i<roots.length;i++)labels[i]=roots[i].contains("emulated/0")?"Almacenamiento interno · "+roots[i]: "Almacenamiento externo / SD · "+roots[i];
            new AlertDialog.Builder(this).setTitle("Selecciona el almacenamiento").setItems(labels,(d,w)->showDirectoryPicker(roots[w])).setNegativeButton("Cancelar",null).show();
            status.setText("Selecciona la unidad donde está tu carpeta DCIM.");
        });}catch(Exception e){runOnUiThread(()->{pickerOpen=false;status.setText("No se pudieron consultar las unidades: "+e.getMessage());});}},"dcim-roots").start();
    }
    private void showDirectoryPicker(String path){
        if(remote==null)return;pickerOpen=true;status.setText("Leyendo carpetas de "+path+"…");
        new Thread(()->{try{String[] dirs=remote.listDirectories(path);runOnUiThread(()->{
            pickerOpen=false;
            if(dirs==null){status.setText("No se pudo leer "+path);return;}
            java.util.ArrayList<String> labels=new java.util.ArrayList<>();java.util.ArrayList<String> targets=new java.util.ArrayList<>();
            File current=new File(path);if(current.getParentFile()!=null&&isStoragePath(current.getParentFile().getPath())){labels.add("⬅  Volver a "+current.getParentFile().getName());targets.add(current.getParentFile().getPath());}
            for(String dir:dirs){String name=new File(dir).getName();labels.add(name);targets.add(dir);}
            if(labels.isEmpty()){status.setText("No hay subcarpetas visibles en "+path);return;}
            AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle("Carpetas · "+path).setItems(labels.toArray(new String[0]),(dialog,which)->{
                String selected=targets.get(which);
                if(selected.equals(path)){return;}
                if("DCIM".equalsIgnoreCase(new File(selected).getName()))confirmDcim(selected);else showDirectoryPicker(selected);
            }).setNegativeButton("Cancelar",null);
            if("DCIM".equalsIgnoreCase(current.getName()))builder.setPositiveButton("Usar esta carpeta DCIM",(d,w)->confirmDcim(path));
            builder.show();status.setText("Busca y selecciona la carpeta DCIM.");
        });}catch(Exception e){runOnUiThread(()->{pickerOpen=false;status.setText("Error leyendo carpetas: "+e.getMessage());});}},"dcim-browse").start();
    }
    private boolean isStoragePath(String path){return path!=null&&(path.equals("/storage")||path.startsWith("/storage/"));}
    private void confirmDcim(String path){
        try{File f=new File(path).getCanonicalFile();if(!"DCIM".equalsIgnoreCase(f.getName())||!f.isDirectory())throw new IllegalArgumentException("La carpeta seleccionada no es DCIM.");
            dcimPath=f.getPath();scan.setEnabled(true);report.setText("Carpeta seleccionada mediante Shizuku:\n"+dcimPath+"\n\nPulsa «Analizar DCIM» para revisar esta carpeta y sus subcarpetas.");status.setText("DCIM seleccionada correctamente.");
        }catch(Exception e){status.setText("No se pudo seleccionar DCIM: "+e.getMessage());}
    }
    private void startScan(){
        if(scanning||remote==null||dcimPath==null)return;scanning=true;scan.setEnabled(false);choose.setEnabled(false);status.setText("Analizando DCIM y sus subcarpetas…");report.setText("El análisis puede tardar si hay miles de archivos. No cierres esta pantalla.");
        final String path=dcimPath;
        new Thread(()->{try{
            String[] result=remote.scanDcim(path);StringBuilder out=new StringBuilder("RESULTADO DEL ANÁLISIS\n\nCarpeta: ").append(path).append("\n");
            for(String line:result)out.append(line).append("\n");
            runOnUiThread(()->{report.setText(out.toString());status.setText("Análisis terminado. No se modificó ningún archivo.");scanning=false;auditComplete=true;scan.setEnabled(true);choose.setEnabled(true);index.setEnabled(true);});
        }catch(Exception e){runOnUiThread(()->{status.setText("No se pudo completar el análisis: "+e.getClass().getSimpleName()+" · "+e.getMessage());scanning=false;scan.setEnabled(true);choose.setEnabled(true);index.setEnabled(false);});}},"dcim-audit").start();
    }

    /**
     * Solicita a Android que vuelva a examinar los medios físicos de DCIM.
     * Solo actualiza el índice multimedia del sistema; no renombra, mueve ni borra archivos.
     */
    private void startIndexing(){
        if(scanning||remote==null||dcimPath==null||!auditComplete)return;
        scanning=true;index.setEnabled(false);scan.setEnabled(false);choose.setEnabled(false);
        status.setText("Preparando reconstrucción del índice de DCIM…");
        report.append("\n\nRECONSTRUCCIÓN DEL ÍNDICE\nSe solicitará a Android que indexe los archivos multimedia reconocidos. Los originales no se modificarán.\n");
        new Thread(()->{
            int processed=0,failed=0;String error=null;
            try{
                final String[] folders={dcimPath};
                int offset=0;
                while(true){
                    String[] batch=remote.findMediaFiles(folders,offset,100);
                    if(batch==null||batch.length==0)break;
                    CountDownLatch latch=new CountDownLatch(batch.length);
                    AtomicInteger errors=new AtomicInteger();
                    MediaScannerConnection.scanFile(this,batch,null,(path,uri)->{
                        if(uri==null)errors.incrementAndGet();
                        latch.countDown();
                    });
                    boolean completed=latch.await(120,TimeUnit.SECONDS);
                    processed+=batch.length;failed+=errors.get();
                    final int done=processed,bad=failed;
                    runOnUiThread(()->status.setText("Indexando DCIM… "+done+" archivos procesados · "+bad+" sin confirmar"));
                    if(!completed)throw new IllegalStateException("Android no confirmó todos los archivos del lote.");
                    offset+=batch.length;
                    if(batch.length<100)break;
                }
            }catch(Exception e){error=e.getClass().getSimpleName()+" · "+e.getMessage();}
            final int done=processed,bad=failed;final String problem=error;
            runOnUiThread(()->{
                scanning=false;scan.setEnabled(true);choose.setEnabled(true);
                if(problem==null){
                    status.setText("Reconstrucción terminada. "+done+" archivos enviados al indexador de Android.");
                    report.append("\nArchivos enviados al indexador: "+done+"\nArchivos sin URI confirmada: "+bad+"\nNo se modificaron los originales.");
                    new AlertDialog.Builder(this).setTitle("Índice multimedia actualizado")
                        .setMessage("Android recibió "+done+" archivos para indexación. Sin confirmación individual: "+bad+".\n\nVuelve a la galería para comprobar cuántas fotografías aparecen ahora.")
                        .setPositiveButton("Volver a la galería",(d,w)->{setResult(RESULT_OK);finish();})
                        .setNegativeButton("Seguir aquí",null).show();
                }else{
                    status.setText("La reconstrucción se detuvo: "+problem);
                    report.append("\nReconstrucción incompleta. Procesados: "+done+" · Sin confirmar: "+bad+"\nMotivo: "+problem);
                    index.setEnabled(auditComplete);
                }
            });
        },"dcim-media-index").start();
    }

}
