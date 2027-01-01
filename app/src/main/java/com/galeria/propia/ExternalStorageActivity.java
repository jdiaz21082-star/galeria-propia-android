package com.galeria.propia;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.graphics.Bitmap;
import android.util.LruCache;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.documentfile.provider.DocumentFile;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

/**
 * Independent SAF-based browser for removable USB and SD-card storage.
 * All file IO is streamed off the main thread; persistent tree grants survive restarts.
 */
// Version 0.17.0: removable-storage browser, SAF transfers, auto-detection and async previews.
public class ExternalStorageActivity extends Activity {
    private static final int BLACK=Color.BLACK, WHITE=Color.WHITE, MUTED=0xffaaaaaa, ACCENT=0xffa52cff;
    private static final int PICK_EXTERNAL=71, PICK_INTERNAL_DEST=72, PICK_INTERNAL_SOURCE=73, PICK_INTERNAL_FILES=74;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    // Keep thumbnail work separate from directory scans and file transfers.
    private final ThreadPoolExecutor thumbnailExecutor=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(8),r->{Thread t=new Thread(r,"otg-gallery-thumbnail");t.setPriority(Thread.MIN_PRIORITY);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final java.util.Set<String> pendingThumbs=ConcurrentHashMap.newKeySet();
    private final LruCache<String,Bitmap> thumbnailCache=new LruCache<String,Bitmap>(12*1024*1024){@Override protected int sizeOf(String key,Bitmap value){return value.getByteCount();}};
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ArrayList<DocumentFile> entries=new ArrayList<>();
    private final HashSet<Uri> selected=new HashSet<>();
    private RecyclerView grid;
    private EntryAdapter adapter;
    private TextView title,status;
    private LinearLayout root,toolbar;
    private DocumentFile current;
    private Uri externalRoot;
    private boolean busy=false;
    private boolean pendingMove=false;
    private ProgressBar progress;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setStatusBarColor(BLACK);getWindow().setNavigationBarColor(BLACK);
        buildUi();
        String saved=getPreferences(MODE_PRIVATE).getString("external_tree",null);
        if(saved!=null){
            try{
                externalRoot=Uri.parse(saved);
                current=DocumentFile.fromTreeUri(this,externalRoot);
                if(current!=null&&current.exists())loadDirectory(current);
                else showConnectPrompt();
            }catch(Exception e){showConnectPrompt();}
        }else showConnectPrompt();
    }
    private boolean receiverRegistered=false;
    private final BroadcastReceiver storageReceiver=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){refreshDetectedVolumes();}
    };
    @Override protected void onResume(){
        super.onResume();
        IntentFilter filter=new IntentFilter();
        filter.addAction(Intent.ACTION_MEDIA_MOUNTED);filter.addAction(Intent.ACTION_MEDIA_REMOVED);filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);filter.addAction(Intent.ACTION_MEDIA_EJECT);filter.addDataScheme("file");
        try{if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(storageReceiver,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(storageReceiver,filter);receiverRegistered=true;}catch(Exception ignored){}
        refreshDetectedVolumes();
    }
    @Override protected void onPause(){if(receiverRegistered){try{unregisterReceiver(storageReceiver);}catch(Exception ignored){}receiverRegistered=false;}super.onPause();}
    private void refreshDetectedVolumes(){
        ArrayList<String> mounted=new ArrayList<>();
        try{StorageManager manager=(StorageManager)getSystemService(STORAGE_SERVICE);if(manager!=null)for(StorageVolume volume:manager.getStorageVolumes())if(volume.isRemovable()&&Environment.MEDIA_MOUNTED.equals(volume.getState()))mounted.add(volume.getDescription(this));}catch(Exception ignored){}
        if(current==null&&!mounted.isEmpty())status.setText("Unidad detectada: "+android.text.TextUtils.join(", ",mounted)+". Pulsa Conectar unidad para autorizar el acceso.");
        else if(current!=null){try{if(!current.exists())status.setText("La unidad se desconectó. Conecta de nuevo el dispositivo.");}catch(Exception e){status.setText("No se puede acceder a la unidad. Comprueba la conexión.");}}
    }
    @Override protected void onDestroy(){super.onDestroy();io.shutdownNow();thumbnailExecutor.shutdownNow();pendingThumbs.clear();thumbnailCache.evictAll();}
    private TextView label(String s,int size,int color){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    private int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private android.graphics.drawable.LayerDrawable eloriaProgressDrawable(){
        android.graphics.drawable.GradientDrawable track=new android.graphics.drawable.GradientDrawable();track.setColor(0xff242424);track.setCornerRadius(dp(3));
        android.graphics.drawable.GradientDrawable fill=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xffff3f9b,0xffa52cff,0xffff8a00,0xff315bff});fill.setCornerRadius(dp(3));
        android.graphics.drawable.LayerDrawable layers=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{track,new android.graphics.drawable.ClipDrawable(fill,Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        layers.setId(0,android.R.id.background);layers.setId(1,android.R.id.progress);return layers;
    }
    private Button button(String s){
        Button b=new Button(this);
        b.setText(s);b.setTextColor(WHITE);b.setAllCaps(false);b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff202020));
        b.setTextSize(15);b.setMinHeight(dp(64));b.setMinimumHeight(dp(64));b.setMinWidth(0);
        b.setPadding(dp(6),dp(6),dp(6),dp(6));b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(true);
        android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();
        shape.setColor(0xff383838);shape.setCornerRadius(dp(12));shape.setStroke(dp(2),0xff858585);
        b.setBackground(shape);b.setElevation(dp(3));return b;
    }
    private void buildUi(){
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BLACK);
        toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setPadding(12,8,12,8);
        Button back=button("‹");toolbar.addView(back,new LinearLayout.LayoutParams(48,52));back.setOnClickListener(v->navigateUp());
        title=label("Almacenamiento externo",20,WHITE);toolbar.addView(title,new LinearLayout.LayoutParams(0,52,1));
        Button more=button("⋮");toolbar.addView(more,new LinearLayout.LayoutParams(48,52));
        more.setOnClickListener(v->showMenu(more));root.addView(toolbar);
        LinearLayout actions=new LinearLayout(this);actions.setPadding(dp(8),dp(8),dp(8),dp(10));actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button connect=button("Conectar unidad");LinearLayout.LayoutParams tabParams=new LinearLayout.LayoutParams(0,dp(68),1f);tabParams.setMargins(dp(3),0,dp(3),0);actions.addView(connect,tabParams);connect.setOnClickListener(v->pickExternal());
        Button importBtn=button("Importar");LinearLayout.LayoutParams importParams=new LinearLayout.LayoutParams(0,dp(68),1f);importParams.setMargins(dp(3),0,dp(3),0);actions.addView(importBtn,importParams);importBtn.setOnClickListener(v->importSelected());
        Button exportBtn=button("Exportar");LinearLayout.LayoutParams exportParams=new LinearLayout.LayoutParams(0,dp(68),1f);exportParams.setMargins(dp(3),0,dp(3),0);actions.addView(exportBtn,exportParams);exportBtn.setOnClickListener(v->pickInternalSource());
        root.addView(actions);
        status=label("Conecta una memoria USB o selecciona una unidad.",12,MUTED);status.setPadding(14,5,14,5);root.addView(status);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setProgressDrawable(eloriaProgressDrawable());progress.setMax(100);progress.setVisibility(View.GONE);root.addView(progress,new LinearLayout.LayoutParams(-1,4));
        grid=new RecyclerView(this);grid.setBackgroundColor(BLACK);grid.setPadding(3,3,3,3);grid.setClipToPadding(false);grid.setLayoutManager(new GridLayoutManager(this,2));grid.setItemAnimator(null);
        adapter=new EntryAdapter();grid.setAdapter(adapter);grid.addOnScrollListener(new RecyclerView.OnScrollListener(){@Override public void onScrollStateChanged(RecyclerView recyclerView,int newState){if(newState==RecyclerView.SCROLL_STATE_IDLE&&adapter.getItemCount()>0){int first=((GridLayoutManager)grid.getLayoutManager()).findFirstVisibleItemPosition();int last=((GridLayoutManager)grid.getLayoutManager()).findLastVisibleItemPosition();if(first>=0&&last>=first)adapter.notifyItemRangeChanged(first,last-first+1);}}});root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            int top,bottom;if(android.os.Build.VERSION.SDK_INT>=30){android.graphics.Insets b=insets.getInsets(android.view.WindowInsets.Type.statusBars()|android.view.WindowInsets.Type.navigationBars());top=b.top;bottom=b.bottom;}
            else{top=insets.getSystemWindowInsetTop();bottom=insets.getSystemWindowInsetBottom();}
            v.setPadding(0,top,0,bottom);return insets;
        });root.requestApplyInsets();
    }
    private void showConnectPrompt(){
        current=null;entries.clear();adapter.notifyDataSetChanged();title.setText("Almacenamiento externo");
        status.setText("Selecciona la memoria USB, disco OTG o tarjeta microSD.");
    }
    private void pickExternal(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i,PICK_EXTERNAL);
    }
    @SuppressLint("WrongConstant")
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null)return;
        if(request==PICK_INTERNAL_FILES){
            ArrayList<Uri> picked=new ArrayList<>();
            if(data.getClipData()!=null){for(int n=0;n<data.getClipData().getItemCount();n++)picked.add(data.getClipData().getItemAt(n).getUri());}
            else if(data.getData()!=null)picked.add(data.getData());
            if(!picked.isEmpty()&&current!=null)transferUrisToExternal(picked,current,pendingMove);
            return;
        }
        if(data.getData()==null)return;
        Uri uri=data.getData();
        int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try{getContentResolver().takePersistableUriPermission(uri,flags);}catch(Exception ignored){}
        if(request==PICK_EXTERNAL){
            externalRoot=uri;getPreferences(MODE_PRIVATE).edit().putString("external_tree",uri.toString()).apply();
            current=DocumentFile.fromTreeUri(this,uri);if(current!=null)loadDirectory(current);
        }else if(request==PICK_INTERNAL_DEST){
            DocumentFile destination=DocumentFile.fromTreeUri(this,uri);
            if(destination!=null)transferSelectedTo(destination,pendingMove);
        }else if(request==PICK_INTERNAL_SOURCE){
            DocumentFile source=DocumentFile.fromTreeUri(this,uri);
            if(source!=null&&current!=null)transferTree(source,current,pendingMove);
        }
    }
    private void loadDirectory(DocumentFile directory){
        if(directory==null||!directory.exists()){showConnectPrompt();return;}
        current=directory;selected.clear();status.setText("Leyendo carpeta…");title.setText(directory.getName()==null?"Unidad externa":directory.getName());
        io.execute(()->{
            ArrayList<DocumentFile> found=new ArrayList<>();
            try{DocumentFile[] children=directory.listFiles();if(children!=null)Collections.addAll(found,children);}
            catch(Exception e){main.post(()->status.setText("No se pudo leer esta unidad o carpeta."));return;}
            Collections.sort(found,(a,b)->{
                if(a.isDirectory()!=b.isDirectory())return a.isDirectory()?-1:1;
                String an=a.getName()==null?"":a.getName(),bn=b.getName()==null?"":b.getName();
                return an.compareToIgnoreCase(bn);
            });
            main.post(()->{entries.clear();entries.addAll(found);adapter.notifyDataSetChanged();status.setText(found.size()+" elementos · "+directory.getUri().getLastPathSegment());});
        });
    }
    private void navigateUp(){
        if(!selected.isEmpty()){selected.clear();adapter.notifyDataSetChanged();updateStatus();return;}
        if(current==null){finish();return;}
        if(externalRoot!=null&&current.getUri().equals(externalRoot)){finish();return;}
        DocumentFile parent=current.getParentFile();
        if(parent==null){current=DocumentFile.fromTreeUri(this,externalRoot);if(current==null)finish();else loadDirectory(current);}
        else loadDirectory(parent);
    }
    @Override public void onBackPressed(){navigateUp();}
    private void updateStatus(){status.setText(selected.isEmpty()?entries.size()+" elementos":selected.size()+" seleccionados");}
    private void showMenu(View anchor){
        android.widget.PopupMenu menu=new android.widget.PopupMenu(this,anchor);
        menu.getMenu().add("Seleccionar todo").setOnMenuItemClickListener(i->{selected.clear();for(DocumentFile f:entries)selected.add(f.getUri());adapter.notifyDataSetChanged();updateStatus();return true;});
        menu.getMenu().add("Cancelar selección").setOnMenuItemClickListener(i->{selected.clear();adapter.notifyDataSetChanged();updateStatus();return true;});
        menu.getMenu().add("Actualizar").setOnMenuItemClickListener(i->{if(current!=null)loadDirectory(current);return true;});
        menu.getMenu().add("Desconectar unidad").setOnMenuItemClickListener(i->{getPreferences(MODE_PRIVATE).edit().remove("external_tree").apply();externalRoot=null;current=null;showConnectPrompt();return true;});
        menu.show();
    }
    private void importSelected(){
        if(current==null){pickExternal();return;}
        if(selected.isEmpty()){Toast.makeText(this,"Selecciona archivos o carpetas para importar.",Toast.LENGTH_SHORT).show();return;}
        new AlertDialog.Builder(this).setTitle("Transferir al teléfono")
            .setItems(new String[]{"Copiar al teléfono","Mover al teléfono"},(d,which)->{
                pendingMove=which==1;
                Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i,PICK_INTERNAL_DEST);
            }).show();
    }
    private void pickInternalSource(){
        if(current==null){Toast.makeText(this,"Primero conecta una unidad externa.",Toast.LENGTH_SHORT).show();return;}
        new AlertDialog.Builder(this).setTitle("Seleccionar contenido del teléfono")
            .setItems(new String[]{"Fotos y videos seleccionados","Carpeta completa"},(d,which)->{
                new AlertDialog.Builder(this).setTitle("Tipo de transferencia")
                    .setItems(new String[]{"Copiar","Mover"},(d2,moveChoice)->{
                        pendingMove=moveChoice==1;
                        Intent i;
                        if(which==0){i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);i.addCategory(Intent.CATEGORY_OPENABLE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);startActivityForResult(i,PICK_INTERNAL_FILES);}
                        else{i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(i,PICK_INTERNAL_SOURCE);}
                    }).show();
            }).show();
    }
    private void transferUrisToExternal(List<Uri> sources,DocumentFile destination,boolean move){
        if(busy)return;busy=true;progress.setIndeterminate(false);progress.setMax(Math.max(1,sources.size()));progress.setProgress(0);progress.setVisibility(View.VISIBLE);status.setText("Transfiriendo archivos seleccionados…");
        io.execute(()->{
            int copied=0;String problem=null;
            try{
                for(Uri uri:sources){
                    String name=displayName(uri);String mime=getContentResolver().getType(uri);if(mime==null)mime=mimeFromName(name);
                    String destName=uniqueName(destination,name);DocumentFile target=destination.createFile(mime,destName);
                    if(target==null)throw new java.io.IOException("No se pudo crear "+name);
                    try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=getContentResolver().openOutputStream(target.getUri(),"w")){
                        if(in==null||out==null)throw new java.io.IOException("No se pudo leer "+name);
                        byte[] buffer=new byte[1024*1024];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);out.flush();
                    }
                    copied++;
                    final int copiedNow=copied;main.post(()->{progress.setProgress(copiedNow);status.setText("Transfiriendo "+copiedNow+" de "+sources.size()+" archivo(s)…");});
                    if(move&&!DocumentsContract.deleteDocument(getContentResolver(),uri))throw new java.io.IOException("Se copió "+name+", pero Android no permitió eliminar el original.");
                }
            }catch(Exception e){problem=e.getMessage();}
            final int done=copied;final String issue=problem;
            main.post(()->{busy=false;progress.setVisibility(View.GONE);status.setText(issue==null?"Transferencia completada · "+done+" archivos":"Transferencia parcial · "+done+" copiados. "+issue);Toast.makeText(this,issue==null?"Transferencia completada":"Transferencia parcial: "+issue,Toast.LENGTH_LONG).show();if(current!=null)loadDirectory(current);});
        });
    }
    private String displayName(Uri uri){
        try(android.database.Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst()){int col=c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);if(col>=0)return c.getString(col);}
        }catch(Exception ignored){}
        String last=uri.getLastPathSegment();return last==null?"archivo":last;
    }
    private String uniqueName(DocumentFile destination,String name){
        if(destination.findFile(name)==null)return name;
        int dot=name.lastIndexOf(".");String stem=dot>0?name.substring(0,dot):name,ext=dot>0?name.substring(dot):"";int n=1;String candidate;
        do{candidate=stem+" ("+(n++)+")"+ext;}while(destination.findFile(candidate)!=null);return candidate;
    }
    private void transferSelectedTo(DocumentFile destination,boolean move){
        ArrayList<DocumentFile> sources=new ArrayList<>();for(DocumentFile f:entries)if(selected.contains(f.getUri()))sources.add(f);
        if(sources.isEmpty())return;runTransfer(sources,destination,move);
    }
    private void transferTree(DocumentFile source,DocumentFile destination,boolean move){
        ArrayList<DocumentFile> sources=new ArrayList<>();sources.add(source);runTransfer(sources,destination,move);
    }
    private void runTransfer(List<DocumentFile> sources,DocumentFile destination,boolean move){
        if(busy)return;busy=true;progress.setVisibility(View.VISIBLE);progress.setIndeterminate(true);status.setText("Preparando transferencia…");
        io.execute(()->{
            int[] counts={0,0};String[] error={null};
            try{
                for(DocumentFile source:sources){
                    copyNode(source,destination,counts);
                    if(move&&!source.delete())throw new java.io.IOException("No se pudo eliminar el origen: "+source.getName());
                }
            }catch(Exception e){error[0]=e.getMessage();}
            final String problem=error[0];main.post(()->{
                busy=false;progress.setVisibility(View.GONE);
                status.setText(problem==null?"Transferencia completada · "+counts[0]+" archivos": "Transferencia incompleta: "+problem);
                if(problem==null){selected.clear();if(current!=null)loadDirectory(current);}
                Toast.makeText(this,problem==null?"Transferencia completada":"No se completó toda la transferencia",Toast.LENGTH_LONG).show();
            });
        });
    }
    private void copyNode(DocumentFile source,DocumentFile destination,int[] counts)throws Exception{
        if(!source.exists())throw new java.io.IOException("El origen dejó de estar disponible.");
        if(source.isDirectory()){
            DocumentFile target=destination.findFile(source.getName());
            if(target==null)target=destination.createDirectory(source.getName());
            if(target==null)throw new java.io.IOException("No se pudo crear la carpeta "+source.getName());
            DocumentFile[] children=source.listFiles();if(children!=null)for(DocumentFile child:children)copyNode(child,target,counts);
        }else{
            String name=source.getName()==null?"archivo":source.getName();
            String mime=getContentResolver().getType(source.getUri());if(mime==null)mime=mimeFromName(name);
            DocumentFile target=destination.findFile(name);
            if(target!=null){String base=name;int dot=name.lastIndexOf('.');String stem=dot>0?name.substring(0,dot):name;String ext=dot>0?name.substring(dot):"";int n=1;while(target!=null){target=destination.findFile(stem+" ("+(n++)+")"+ext);}}
            target=destination.createFile(mime,nameForDestination(destination,name));
            if(target==null)throw new java.io.IOException("No se pudo crear "+name);
            try(InputStream in=getContentResolver().openInputStream(source.getUri());OutputStream out=getContentResolver().openOutputStream(target.getUri(),"w")){
                if(in==null||out==null)throw new java.io.IOException("No se pudo abrir "+name);
                byte[] buffer=new byte[1024*1024];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);out.flush();
            }
            counts[0]++;
        }
    }
    private String nameForDestination(DocumentFile dest,String name){
        if(dest.findFile(name)==null)return name;
        int dot=name.lastIndexOf('.');String stem=dot>0?name.substring(0,dot):name,ext=dot>0?name.substring(dot):"";
        int n=1;String candidate;do{candidate=stem+" ("+(n++)+")"+ext;}while(dest.findFile(candidate)!=null);return candidate;
    }
    private String mimeFromName(String name){
        String n=name.toLowerCase(java.util.Locale.ROOT);
        if(n.endsWith(".jpg")||n.endsWith(".jpeg"))return "image/jpeg";
        if(n.endsWith(".png"))return "image/png";if(n.endsWith(".webp"))return "image/webp";if(n.endsWith(".gif"))return "image/gif";
        if(n.endsWith(".mp4")||n.endsWith(".m4v"))return "video/mp4";if(n.endsWith(".mov"))return "video/quicktime";if(n.endsWith(".mkv"))return "video/x-matroska";if(n.endsWith(".3gp"))return "video/3gpp";
        return "application/octet-stream";
    }
    private class EntryAdapter extends RecyclerView.Adapter<EntryAdapter.Holder>{
        class Holder extends RecyclerView.ViewHolder{FrameLayout cell;ImageView image;TextView caption,mark;Holder(FrameLayout c,ImageView i,TextView t,TextView m){super(c);cell=c;image=i;caption=t;mark=m;}}
        @Override public int getItemCount(){return entries.size();}
        @Override public Holder onCreateViewHolder(ViewGroup parent,int type){
            FrameLayout cell=new FrameLayout(ExternalStorageActivity.this);cell.setBackgroundColor(0xff101010);
            ImageView image=new ImageView(ExternalStorageActivity.this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);cell.addView(image,new FrameLayout.LayoutParams(-1,-1));
            TextView caption=label("",13,WHITE);caption.setPadding(7,22,5,6);caption.setBackgroundColor(0x99000000);cell.addView(caption,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            TextView mark=label("✓",20,WHITE);mark.setGravity(Gravity.CENTER);mark.setBackgroundColor(0x99000000);mark.setVisibility(View.GONE);cell.addView(mark,new FrameLayout.LayoutParams(34,34,Gravity.TOP|Gravity.RIGHT));
            int w=Math.max(1,getResources().getDisplayMetrics().widthPixels/2);RecyclerView.LayoutParams lp=new RecyclerView.LayoutParams(-1,w);lp.setMargins(2,2,2,2);cell.setLayoutParams(lp);
            return new Holder(cell,image,caption,mark);
        }
        @Override public void onBindViewHolder(Holder h,int position){
            DocumentFile f=entries.get(position);Uri uri=f.getUri();boolean folder=f.isDirectory();h.caption.setText((folder?"📁 ":"")+f.getName());h.mark.setVisibility(selected.contains(uri)?View.VISIBLE:View.GONE);
            h.image.setImageDrawable(null);
            if(!folder&&(mimeFromName(f.getName()==null?"":f.getName()).startsWith("image/")||mimeFromName(f.getName()==null?"":f.getName()).startsWith("video/"))){
                loadExternalThumbnail(uri,h.image);
            }else{h.image.setTag(null);h.image.setImageDrawable(null);h.image.setBackgroundColor(folder?0xff181818:BLACK);}
            h.cell.setOnLongClickListener(v->{if(selected.contains(uri))selected.remove(uri);else selected.add(uri);notifyDataSetChanged();updateStatus();return true;});
            h.cell.setOnClickListener(v->{if(!selected.isEmpty()){if(selected.contains(uri))selected.remove(uri);else selected.add(uri);notifyDataSetChanged();updateStatus();}else if(folder)loadDirectory(f);else openFile(f);});
        }
    }
    private void loadExternalThumbnail(Uri uri,ImageView target){
        // Decode thumbnails only after scrolling settles; avoid bursts of SAF IO.
        if(grid!=null&&grid.getScrollState()!=RecyclerView.SCROLL_STATE_IDLE)return;
        final String key=uri.toString();target.setTag(key);
        Bitmap cached=thumbnailCache.get(key);if(cached!=null){target.setImageBitmap(cached);return;}
        target.setImageDrawable(null);
        if(!pendingThumbs.add(key))return;
        try{
            thumbnailExecutor.execute(()->{
                Bitmap bitmap=null;
                try{if(android.os.Build.VERSION.SDK_INT>=29)bitmap=getContentResolver().loadThumbnail(uri,new android.util.Size(256,256),null);}
                catch(Exception ignored){}
                if(bitmap!=null){
                    int longest=Math.max(bitmap.getWidth(),bitmap.getHeight());
                    if(longest>320){float scale=320f/longest;Bitmap smaller=Bitmap.createScaledBitmap(bitmap,Math.max(1,Math.round(bitmap.getWidth()*scale)),Math.max(1,Math.round(bitmap.getHeight()*scale)),true);if(smaller!=bitmap)bitmap.recycle();bitmap=smaller;}
                }
                Bitmap result=bitmap;
                main.post(()->{
                    pendingThumbs.remove(key);
                    if(result!=null&&!isFinishing()&&!isDestroyed()){
                        thumbnailCache.put(key,result);
                        if(key.equals(target.getTag()))target.setImageBitmap(result);
                    }
                });
            });
        }catch(RejectedExecutionException ignored){pendingThumbs.remove(key);}
    }
    private void openFile(DocumentFile f){
        String name=f.getName()==null?"":f.getName();
        String mime=getContentResolver().getType(f.getUri());if(mime==null)mime=mimeFromName(name);
        if(mime.startsWith("image/")){
            ArrayList<String> photos=new ArrayList<>();int start=0;
            for(DocumentFile item:entries){
                String itemName=item.getName()==null?"":item.getName();
                String itemMime=getContentResolver().getType(item.getUri());if(itemMime==null)itemMime=mimeFromName(itemName);
                if(!item.isDirectory()&&itemMime.startsWith("image/")){
                    if(item.getUri().equals(f.getUri()))start=photos.size();
                    photos.add(item.getUri().toString());
                }
            }
            ViewerActivity.setPhotoItems(photos);
            Intent viewer=new Intent(ExternalStorageActivity.this,ViewerActivity.class);
            viewer.setData(f.getUri());viewer.putExtra("photo_index",start);
            try{startActivity(viewer);}catch(Exception e){Toast.makeText(this,"No se pudo abrir la fotografía.",Toast.LENGTH_SHORT).show();}
            return;
        }
        Intent i=new Intent(Intent.ACTION_VIEW);i.setDataAndType(f.getUri(),mime);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivity(Intent.createChooser(i,"Abrir video con"));}catch(Exception e){Toast.makeText(this,"No hay un reproductor compatible.",Toast.LENGTH_SHORT).show();}
    }
}

// Preview rebuild after MainActivity compilation fix.
