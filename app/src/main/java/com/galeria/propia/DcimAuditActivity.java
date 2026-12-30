package com.galeria.propia;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.graphics.Color;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.LinkedHashSet;
import java.util.Set;
import rikka.shizuku.Shizuku;

/** Auditoría de DCIM: solo lectura, limitada a la carpeta seleccionada y sus descendientes. */
public class DcimAuditActivity extends Activity {
    private static final int PICK_DCIM=8101, REQUEST_SHIZUKU=8102;
    private TextView status, report;
    private Button choose, scan;
    private String dcimPath, selectedVolume;
    private INomediaService remote;
    private boolean bound=false, scanning=false;
    private Shizuku.UserServiceArgs serviceArgs;
    private final ServiceConnection connection=new ServiceConnection(){
        @Override public void onServiceConnected(ComponentName n, IBinder b){remote=INomediaService.Stub.asInterface(b);bound=true;runOnUiThread(()->{status.setText("Servicio de análisis conectado.");scan.setEnabled(true);});}
        @Override public void onServiceDisconnected(ComponentName n){remote=null;bound=false;runOnUiThread(()->status.setText("Se perdió la conexión con Shizuku."));}
    };
    private final Shizuku.OnRequestPermissionResultListener permissionListener=(code,result)->{if(code==REQUEST_SHIZUKU){if(result==PackageManager.PERMISSION_GRANTED)connectService();else status.setText("No se concedió permiso de Shizuku.");}};
    private final Shizuku.OnBinderReceivedListener binderListener=()->runOnUiThread(this::connectOrRequest);
    private final Shizuku.OnBinderDeadListener deadListener=()->runOnUiThread(()->{remote=null;bound=false;status.setText("Shizuku se desconectó.");scan.setEnabled(false);});

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(Color.BLACK);getWindow().setNavigationBarColor(Color.BLACK);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(18,18,18,18);root.setBackgroundColor(Color.BLACK);
        TextView heading=new TextView(this);heading.setText("Auditoría de DCIM");heading.setTextSize(23);heading.setTextColor(Color.WHITE);root.addView(heading);
        TextView intro=new TextView(this);intro.setText("Selecciona la carpeta DCIM de tu teléfono o tarjeta SD. Se revisarán únicamente esa carpeta y sus subcarpetas. El análisis no modifica fotografías, videos ni archivos .nomedia.");intro.setTextSize(14);intro.setTextColor(0xffcccccc);intro.setPadding(0,10,0,14);root.addView(intro);
        status=new TextView(this);status.setTextColor(0xff80cbc4);status.setTextSize(14);root.addView(status);
        choose=new Button(this);choose.setText("Seleccionar carpeta DCIM");choose.setOnClickListener(v->pickDcim());root.addView(choose);
        scan=new Button(this);scan.setText("Analizar DCIM");scan.setEnabled(false);scan.setOnClickListener(v->startScan());root.addView(scan);
        ScrollView scroll=new ScrollView(this);report=new TextView(this);report.setTextColor(Color.WHITE);report.setTextSize(14);report.setTextIsSelectable(true);report.setPadding(0,14,0,20);scroll.addView(report);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        Shizuku.addRequestPermissionResultListener(permissionListener);Shizuku.addBinderReceivedListenerSticky(binderListener);Shizuku.addBinderDeadListener(deadListener);
        status.setText("Selecciona DCIM para comenzar.");pickDcim();
    }
    @Override protected void onDestroy(){
        Shizuku.removeRequestPermissionResultListener(permissionListener);Shizuku.removeBinderReceivedListener(binderListener);Shizuku.removeBinderDeadListener(deadListener);
        if(bound&&serviceArgs!=null)try{Shizuku.unbindUserService(serviceArgs,connection,true);}catch(Exception ignored){}
        super.onDestroy();
    }
    private void pickDcim(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(i,PICK_DCIM);}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=PICK_DCIM||result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        try{
            String id=DocumentsContract.getTreeDocumentId(uri);String[] parts=id.split(":",2);
            if(parts.length!=2||!parts[1].replaceAll("/+$","").endsWith("DCIM"))throw new IllegalArgumentException("Debes seleccionar la carpeta DCIM, no otra carpeta.");
            String base="primary".equalsIgnoreCase(parts[0])?"/storage/emulated/0":"/storage/"+parts[0];
            File f=new File(base+"/"+parts[1].replaceAll("/+$","")).getCanonicalFile();
            if(!"DCIM".equals(f.getName()))throw new IllegalArgumentException("No se pudo confirmar la carpeta DCIM seleccionada.");
            getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);dcimPath=f.getPath();selectedVolume=parts[0];
            report.setText("Carpeta seleccionada:\n"+dcimPath+"\n\nPulsa «Analizar DCIM» para iniciar la revisión.");connectOrRequest();
        }catch(Exception e){dcimPath=null;scan.setEnabled(false);new AlertDialog.Builder(this).setTitle("Selecciona DCIM").setMessage(e.getMessage()+"\n\nAbre el almacenamiento y selecciona la carpeta DCIM.").setPositiveButton("Volver a elegir",(d,w)->pickDcim()).setNegativeButton("Cerrar",null).show();}
    }
    private void connectOrRequest(){
        if(dcimPath==null)return;
        if(!Shizuku.pingBinder()){status.setText("Abre Shizuku e inicia su servicio; después vuelve a esta pantalla.");scan.setEnabled(false);return;}
        if(Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED){try{Shizuku.requestPermission(REQUEST_SHIZUKU);}catch(Exception e){status.setText("No se pudo solicitar permiso: "+e.getMessage());}return;}
        connectService();
    }
    private void connectService(){
        if(remote!=null){scan.setEnabled(true);return;}if(bound)return;
        try{serviceArgs=new Shizuku.UserServiceArgs(new ComponentName(this,NomediaUserService.class)).tag("galeria-propia-nomedia").version(2).daemon(false).processNameSuffix("dcimaudit");Shizuku.bindUserService(serviceArgs,connection);status.setText("Conectando con Shizuku…");}
        catch(Exception e){status.setText("No se pudo conectar con Shizuku: "+e.getMessage());}
    }
    private void startScan(){
        if(scanning||remote==null||dcimPath==null)return;scanning=true;scan.setEnabled(false);choose.setEnabled(false);status.setText("Analizando DCIM y sus subcarpetas…");report.setText("El análisis puede tardar si hay miles de archivos. No cierres esta pantalla.");
        final String path=dcimPath;
        new Thread(()->{try{
            String[] result=remote.scanDcim(path);StringBuilder out=new StringBuilder("RESULTADO DEL ANÁLISIS\n\nCarpeta: ").append(path).append("\n");
            for(String line:result)out.append(line).append("\n");
            int indexed=countMediaStoreRows();out.append("\nREGISTRO DE ANDROID (MediaStore)\nFotos y videos registrados dentro de DCIM: ").append(indexed).append("\n");
            out.append("\nLa diferencia es orientativa: puede incluir formatos desconocidos o archivos que no son fotos/videos. Los archivos pendientes o no indexados se revisarán en una siguiente fase.");
            runOnUiThread(()->{report.setText(out.toString());status.setText("Análisis terminado. No se modificó ningún archivo.");scanning=false;scan.setEnabled(true);choose.setEnabled(true);});
        }catch(Exception e){runOnUiThread(()->{status.setText("No se pudo completar el análisis: "+e.getClass().getSimpleName()+" · "+e.getMessage());scanning=false;scan.setEnabled(true);choose.setEnabled(true);});}},"dcim-audit").start();
    }
    private int countMediaStoreRows(){
        int total=0;if(android.os.Build.VERSION.SDK_INT<29||selectedVolume==null)return total;
        String volume="primary".equalsIgnoreCase(selectedVolume)?MediaStore.VOLUME_EXTERNAL_PRIMARY:selectedVolume;
        for(Uri uri:new Uri[]{MediaStore.Images.Media.getContentUri(volume),MediaStore.Video.Media.getContentUri(volume)}){
            try(Cursor c=getContentResolver().query(uri,new String[]{MediaStore.MediaColumns._ID},MediaStore.MediaColumns.RELATIVE_PATH+" LIKE ?",new String[]{"DCIM/%"},null)){if(c!=null)total+=c.getCount();}catch(Exception ignored){}
        }return total;
    }
}
