package com.galeria.propia;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.content.SharedPreferences;
import android.text.InputType;
import android.util.LruCache;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.Color;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Date;
import java.text.DateFormat;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BLACK=Color.BLACK, WHITE=Color.WHITE, MUTED=0xffaaaaaa, ACCENT=0xff80cbc4;
    private final ArrayList<Photo> photos=new ArrayList<>();
    private final ArrayList<Album> albums=new ArrayList<>();
    private final HashSet<Uri> selected=new HashSet<>();
    private final HashSet<String> selectedAlbums=new HashSet<>();
    private final ArrayList<Photo> visiblePhotos=new ArrayList<>();
    private final ArrayDeque<NavState> history=new ArrayDeque<>();
    private final ThreadPoolExecutor loader=new ThreadPoolExecutor(3,3,0L,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(128),new ThreadPoolExecutor.AbortPolicy());
    private final ExecutorService catalogLoader=Executors.newSingleThreadExecutor();
    private final Set<String> pendingThumbs=ConcurrentHashMap.newKeySet();
    private final Handler main=new Handler(Looper.getMainLooper());
    private SmartOrganizer smartOrganizer;
    private ProgressDialog indexingDialog;
    private int indexingTotal=0,indexingDone=0;
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(24*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){return value.getByteCount();}
    };
    private GridView grid;
    private PhotoAdapter adapter;
    private TextView title,status,photosTab,albumsTab;
    private boolean albumMode=false,searchMode=false,albumSelectionMode=false,limitedNoticeShown=false,lastFullAccess=false;
    private String filter="",sort="date";
    private boolean ascending=false;
    private int columns=3;
    private ScaleGestureDetector scaleDetector;
    private static final int REQUEST=41;
    private static final int HIDE_FOLDER_REQUEST=42;
    private static final String PREFS="gallery_hidden_folders";
    private String pendingFolderName="";
    private long personFilterId=-1;
    private String personFilterName="";
    private HashSet<String> activePersonUris=new HashSet<>();

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        smartOrganizer=new SmartOrganizer(this);
        getWindow().setStatusBarColor(BLACK); getWindow().setNavigationBarColor(BLACK);
        buildUi();
        lastFullAccess=hasFullImageAccess();
        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                int next=columns+(d.getScaleFactor()<1?1:-1);
                columns=Math.max(2,Math.min(7,next)); grid.setNumColumns(columns); adapter.notifyDataSetChanged(); return true;
            }
        });
        if(hasPermission()){loadPhotos();showLimitedAccessNotice();} else requestGalleryPermissions();
    }
    @Override protected void onResume(){
        super.onResume();
        boolean full=hasFullImageAccess();
        if(full!=lastFullAccess){
            lastFullAccess=full;
            if(hasPermission())loadPhotos();
        }
    }
    @Override protected void onDestroy(){super.onDestroy();loader.shutdownNow();catalogLoader.shutdownNow();if(smartOrganizer!=null){smartOrganizer.closeModels();smartOrganizer.close();}}
    private String permission(){return Build.VERSION.SDK_INT>=33?Manifest.permission.READ_MEDIA_IMAGES:Manifest.permission.READ_EXTERNAL_STORAGE;}
    private boolean hasFullImageAccess(){
        return Build.VERSION.SDK_INT>=33
            ? checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED
            : checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
    }
    private boolean hasPermission(){
        if(Build.VERSION.SDK_INT>=34)
            return hasFullImageAccess() || checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED;
        return hasFullImageAccess();
    }
    private void showLimitedAccessNotice(){
        if(Build.VERSION.SDK_INT<34 || hasFullImageAccess() || limitedNoticeShown)return;
        limitedNoticeShown=true;
        new AlertDialog.Builder(this).setTitle("Acceso limitado a fotografías")
            .setMessage("Android está permitiendo que Galería Propia vea solamente algunas fotografías. Para mostrar todos tus álbumes e imágenes, cambia el permiso a «Permitir todas las fotos y vídeos» en los ajustes de la aplicación.")
            .setPositiveButton("Abrir ajustes",(d,w)->{
                Intent intent=new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:"+getPackageName()));
                startActivity(intent);
            }).setNegativeButton("Ahora no",null).show();
    }
    private void requestGalleryPermissions(){
        if(Build.VERSION.SDK_INT>=34)
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},REQUEST);
        else requestPermissions(new String[]{permission()},REQUEST);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==REQUEST&&hasPermission()){loadPhotos();showLimitedAccessNotice();}
        else Toast.makeText(this,"Autoriza el acceso a tus fotografías para continuar.",Toast.LENGTH_LONG).show();
    }

    private TextView text(String value,int size,int color){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    private void buildUi(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BLACK);
        LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(16,8,12,8);
        TextView menu=text("☰",27,WHITE);bar.addView(menu,new LinearLayout.LayoutParams(48,52));
        menu.setOnClickListener(v->showMainMenu(menu));
        title=text("Galería",23,WHITE);bar.addView(title,new LinearLayout.LayoutParams(0,52,1));
        TextView search=text("⌕",30,WHITE);
        LinearLayout.LayoutParams searchLp=new LinearLayout.LayoutParams(50,52);
        searchLp.rightMargin=12;
        bar.addView(search,searchLp);
        search.setGravity(Gravity.CENTER);
        search.setOnClickListener(v->showSearch());
        TextView more=text("⋮",28,WHITE);
        LinearLayout.LayoutParams moreLp=new LinearLayout.LayoutParams(44,52);
        bar.addView(more,moreLp);
        more.setGravity(Gravity.CENTER);
        more.setOnClickListener(v->showOptions(more));
        root.addView(bar);
        LinearLayout tabs=new LinearLayout(this);tabs.setPadding(12,0,12,0);
        photosTab=text("FOTOGRAFÍAS",16,WHITE);photosTab.setGravity(Gravity.CENTER);photosTab.setPadding(12,12,12,12);
        albumsTab=text("ÁLBUMES",16,WHITE);albumsTab.setGravity(Gravity.CENTER);albumsTab.setPadding(12,12,12,12);
        tabs.addView(photosTab,new LinearLayout.LayoutParams(0,56,1));tabs.addView(albumsTab,new LinearLayout.LayoutParams(0,56,1));
        photosTab.setOnClickListener(v->setMode(false));albumsTab.setOnClickListener(v->setMode(true));root.addView(tabs);
        View line=new View(this);line.setBackgroundColor(0xff242424);root.addView(line,new LinearLayout.LayoutParams(-1,1));
        status=text("Cargando fotografías…",12,MUTED);status.setPadding(16,6,16,6);
        status.setOnClickListener(v->{if(!hasFullImageAccess()){limitedNoticeShown=false;showLimitedAccessNotice();}});
        root.addView(status);
        grid=new GridView(this);grid.setBackgroundColor(BLACK);grid.setNumColumns(columns);grid.setVerticalSpacing(2);grid.setHorizontalSpacing(2);grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setClipToPadding(false);grid.setPadding(2,2,2,2);
        adapter=new PhotoAdapter();grid.setAdapter(adapter);
        grid.setOnTouchListener((v,e)->{scaleDetector.onTouchEvent(e);return false;});
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        // Android 15 enforces edge-to-edge for targetSdk 35. Keep app controls
        // below the status bar and above the navigation bar, without hiding either.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars()
                );
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(0, top, 0, bottom);
            return insets;
        });
        root.requestApplyInsets();
        updateHeader();
    }
    private void setMode(boolean albumsMode){navigateTo(albumsMode,"");}
    private void navigateTo(boolean albumsMode,String newFilter){
        if(this.albumMode!=albumsMode || !this.filter.equals(newFilter)){
            history.push(new NavState(this.albumMode,this.filter));
        }
        this.albumMode=albumsMode;this.filter=newFilter;personFilterId=-1;personFilterName="";activePersonUris.clear();selected.clear();selectedAlbums.clear();albumSelectionMode=false;
        updateHeader();adapter.notifyDataSetChanged();
    }
    @Override public void onBackPressed(){
        if(!selected.isEmpty()){
            selected.clear();adapter.notifyDataSetChanged();updateStatus();return;
        }
        if(albumSelectionMode || !selectedAlbums.isEmpty()){
            selectedAlbums.clear();albumSelectionMode=false;adapter.notifyDataSetChanged();updateStatus();return;
        }
        if(personFilterId>=0){
            personFilterId=-1;personFilterName="";activePersonUris.clear();
            if(!history.isEmpty()){NavState previous=history.pop();albumMode=previous.albumMode;filter=previous.filter;}
            updateHeader();adapter.notifyDataSetChanged();return;
        }
        if(!history.isEmpty()){
            NavState previous=history.pop();albumMode=previous.albumMode;filter=previous.filter;
            updateHeader();adapter.notifyDataSetChanged();return;
        }
        if(albumMode){albumMode=false;filter="";updateHeader();adapter.notifyDataSetChanged();return;}
        if(!filter.isEmpty()){filter="";updateHeader();adapter.notifyDataSetChanged();return;}
        super.onBackPressed();
    }
    private void updateHeader(){
        rebuildVisiblePhotos();
        title.setText(personFilterId>=0?personFilterName:(albumMode?"Álbumes":"Galería"));
        photosTab.setTextColor(WHITE);albumsTab.setTextColor(WHITE);
        photosTab.setBackgroundColor(albumMode?BLACK:0xff245b56);
        albumsTab.setBackgroundColor(albumMode?0xff245b56:BLACK);
        updateStatus();
    }
    private void updateStatus(){
        if(status==null)return;
        if(albumMode)status.setText(albums.size()+" álbumes"+(albumSelectionMode?" · Selección activada":"")+(selectedAlbums.isEmpty()?"":" · "+selectedAlbums.size()+" seleccionados"));
        else status.setText(visiblePhotos.size()+" de "+photos.size()+" fotografías"+(selected.isEmpty()?"":" · "+selected.size()+" seleccionadas"));
    }

    private void loadPhotos(){
        status.setText("Cargando fotografías…");
        catalogLoader.execute(()->{
            ArrayList<Photo> found=new ArrayList<>();ArrayList<Album> foundAlbums=new ArrayList<>();
            Uri collection=Build.VERSION.SDK_INT>=29?MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL):MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] projection={MediaStore.Images.Media._ID,MediaStore.Images.Media.DISPLAY_NAME,MediaStore.Images.Media.DATE_ADDED,MediaStore.Images.Media.DATE_TAKEN,MediaStore.Images.Media.SIZE,MediaStore.Images.Media.BUCKET_DISPLAY_NAME,MediaStore.Images.Media.BUCKET_ID,MediaStore.Images.Media.WIDTH,MediaStore.Images.Media.HEIGHT,MediaStore.Images.Media.LATITUDE,MediaStore.Images.Media.LONGITUDE};
            try(Cursor c=getContentResolver().query(collection,projection,null,null,MediaStore.Images.Media.DATE_ADDED+" DESC")){
                if(c!=null){int id=c.getColumnIndexOrThrow(MediaStore.Images.Media._ID),name=c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME),date=c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED),taken=c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN),size=c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE),bucket=c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME),bid=c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID),width=c.getColumnIndex(MediaStore.Images.Media.WIDTH),height=c.getColumnIndex(MediaStore.Images.Media.HEIGHT),lat=c.getColumnIndex(MediaStore.Images.Media.LATITUDE),lon=c.getColumnIndex(MediaStore.Images.Media.LONGITUDE);
                    java.util.LinkedHashMap<String,Album> map=new java.util.LinkedHashMap<>();
                    while(c.moveToNext()){
                        Uri uri=ContentUris.withAppendedId(collection,c.getLong(id));String folder=c.getString(bucket);if(folder==null||folder.isEmpty())folder="Otras fotografías";
                        String location=(lat>=0&&lon>=0&&!c.isNull(lat)&&!c.isNull(lon))?c.getString(lat)+","+c.getString(lon):"";
                        String rawBucketId=c.isNull(bid)?null:c.getString(bid);
                        String key=(rawBucketId==null||rawBucketId.trim().isEmpty())?"folder:"+folder:rawBucketId;
                        Photo ph=new Photo(uri,c.getString(name),(c.getLong(taken)>0?c.getLong(taken)/1000:c.getLong(date)),c.getLong(size),folder,key,width>=0&&!c.isNull(width)?c.getInt(width):0,height>=0&&!c.isNull(height)?c.getInt(height):0,location);found.add(ph);
                        Album a=map.get(key);if(a==null){a=new Album(key,folder,uri);map.put(key,a);}a.count++;
                    }foundAlbums.addAll(map.values());
                }
            }catch(Exception e){main.post(()->Toast.makeText(this,"No se pudieron leer las fotografías.",Toast.LENGTH_LONG).show());}
            ArrayList<Photo> result=found;ArrayList<Album> albumResult=foundAlbums;
            main.post(()->{photos.clear();photos.addAll(result);albums.clear();albums.addAll(albumResult);selected.retainAll(photoUris());applySort();rebuildVisiblePhotos();updateStatus();adapter.notifyDataSetChanged();});
        });
    }
    private HashSet<Uri> photoUris(){HashSet<Uri>s=new HashSet<>();for(Photo p:photos)s.add(p.uri);return s;}
    private void rebuildVisiblePhotos(){
        visiblePhotos.clear();
        if(!albumMode)for(Photo p:photos)if(personFilterId>=0?activePersonUris.contains(p.uri.toString()):(filter.isEmpty()||matches(p)))visiblePhotos.add(p);
    }
    private void applySort(){
        Comparator<Photo> comp;
        if("name".equals(sort))comp=Comparator.comparing(p->p.name==null?"":p.name.toLowerCase(Locale.ROOT));
        else if("size".equals(sort))comp=Comparator.comparingLong(p->p.size);
        else comp=Comparator.comparingLong(p->p.date);
        if(!ascending)comp=comp.reversed();Collections.sort(photos,comp);
    }
    private void showMainMenu(View anchor){
        PopupMenu pm=new PopupMenu(this,anchor);
        String[] items={"Fotografías","Álbumes","Buscar","Organizador inteligente: analizar fotos","Personas","Estado del organizador","Ordenar","Tamaño de miniaturas","Actualizar","Acerca de"};
        for(int i=0;i<items.length;i++)pm.getMenu().add(0,i,i,items[i]);
        pm.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 0:setMode(false);return true;case 1:setMode(true);return true;case 2:showSearch();return true;case 3:startSmartIndex();return true;case 4:showPeople();return true;case 5:showIndexStatus();return true;case 6:showSort(anchor);return true;case 7:chooseColumns();return true;case 8:loadPhotos();return true;case 9:about();return true;}return false;});
        pm.show();
    }
    private void showOptions(View anchor){
        PopupMenu pm=new PopupMenu(this,anchor);
        if(albumMode){
            pm.getMenu().add("Seleccionar carpetas").setOnMenuItemClickListener(i->{albumSelectionMode=true;selectedAlbums.clear();adapter.notifyDataSetChanged();updateStatus();return true;});
            pm.getMenu().add("Seleccionar todos los álbumes").setOnMenuItemClickListener(i->{albumSelectionMode=true;for(Album a:albums)selectedAlbums.add(a.id);adapter.notifyDataSetChanged();updateStatus();return true;});
            pm.getMenu().add("Finalizar selección").setOnMenuItemClickListener(i->{albumSelectionMode=false;adapter.notifyDataSetChanged();updateStatus();return true;});
            pm.getMenu().add("Cancelar selección").setOnMenuItemClickListener(i->{selectedAlbums.clear();albumSelectionMode=false;adapter.notifyDataSetChanged();updateStatus();return true;});
            pm.getMenu().add("Ocultar carpeta…").setOnMenuItemClickListener(i->{chooseFolderToHide();return true;});
        }
        pm.getMenu().add("Seleccionar todo").setOnMenuItemClickListener(i->{selectAll();return true;});
        pm.getMenu().add("Compartir seleccionadas").setOnMenuItemClickListener(i->{shareSelected();return true;});
        pm.getMenu().add("Detalles de fotografía").setOnMenuItemClickListener(i->{showDetails();return true;});
        pm.getMenu().add("Cancelar selección").setOnMenuItemClickListener(i->{selected.clear();adapter.notifyDataSetChanged();updateStatus();return true;});
        pm.getMenu().add("Ordenar").setOnMenuItemClickListener(i->{showSort(anchor);return true;});
        pm.getMenu().add("Ocultar carpeta…").setOnMenuItemClickListener(i->{chooseFolderToHide();return true;});
        pm.getMenu().add("Mostrar carpetas ocultas").setOnMenuItemClickListener(i->{showHiddenFolders();return true;});
        pm.getMenu().add("Actualizar").setOnMenuItemClickListener(i->{loadPhotos();return true;});
        pm.show();
    }
    private void showSort(View anchor){
        String[] options={"Fecha (más recientes primero)","Fecha (más antiguas primero)","Nombre (A–Z)","Tamaño"};
        new AlertDialog.Builder(this).setTitle("Ordenar fotografías").setItems(options,(d,w)->{if(w<2){sort="date";ascending=w==1;}else if(w==2){sort="name";ascending=true;}else{sort="size";ascending=false;}applySort();adapter.notifyDataSetChanged();}).show();
    }
    private void chooseColumns(){
        String[] opts={"2 columnas","3 columnas","4 columnas","5 columnas","6 columnas","7 columnas"};
        new AlertDialog.Builder(this).setTitle("Tamaño de miniaturas").setSingleChoiceItems(opts,columns-2,(d,w)->{columns=w+2;grid.setNumColumns(columns);adapter.notifyDataSetChanged();d.dismiss();}).setNegativeButton("Cancelar",null).show();
    }
    private void showSearch(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("nombre:foto fecha:AAAA-MM-DD contenido:perro color:azul");input.setInputType(InputType.TYPE_CLASS_TEXT);input.setTextColor(WHITE);input.setHintTextColor(MUTED);input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        new AlertDialog.Builder(this).setTitle("Buscar").setView(input).setPositiveButton("Buscar",(d,w)->{filter=input.getText().toString().trim().toLowerCase(Locale.ROOT);albumMode=false;rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();}).setNeutralButton("Limpiar",(d,w)->{filter="";rebuildVisiblePhotos();adapter.notifyDataSetChanged();}).setNegativeButton("Cancelar",null).show();
    }
    private void chooseFolderToHide(){
        new AlertDialog.Builder(this).setTitle("Ocultar carpeta")
            .setMessage("Selecciona la carpeta de fotografías que deseas ocultar. Android pedirá autorización para crear el archivo .nomedia dentro de ella.")
            .setPositiveButton("Elegir carpeta",(d,w)->{
                Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(intent,HIDE_FOLDER_REQUEST);
            }).setNegativeButton("Cancelar",null).show();
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=HIDE_FOLDER_REQUEST||resultCode!=RESULT_OK||data==null||data.getData()==null)return;
        Uri tree=data.getData();
        try{
            getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            String docId=DocumentsContract.getTreeDocumentId(tree);
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,docId);
            boolean exists=false;
            try(Cursor cur=getContentResolver().query(children,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                if(cur!=null)while(cur.moveToNext())if(".nomedia".equals(cur.getString(0)))exists=true;
            }
            if(!exists)DocumentsContract.createDocument(getContentResolver(),root,"application/octet-stream",".nomedia");
            SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
            HashSet<String> hidden=new HashSet<>(prefs.getStringSet("uris",new HashSet<>()));
            hidden.add(tree.toString());prefs.edit().putStringSet("uris",hidden).apply();
            Toast.makeText(this,"Carpeta oculta. Android actualizará su índice multimedia.",Toast.LENGTH_LONG).show();
            loadPhotos();
        }catch(Exception e){Toast.makeText(this,"No se pudo ocultar la carpeta. Comprueba que concediste permiso de escritura.",Toast.LENGTH_LONG).show();}
    }
    private void showHiddenFolders(){
        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        HashSet<String> hidden=new HashSet<>(prefs.getStringSet("uris",new HashSet<>()));
        if(hidden.isEmpty()){new AlertDialog.Builder(this).setTitle("Carpetas ocultas").setMessage("No hay carpetas ocultas registradas.").setPositiveButton("Cerrar",null).show();return;}
        String[] entries=hidden.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("Mostrar carpeta oculta")
            .setItems(entries,(d,which)->restoreHiddenFolder(entries[which])).setNegativeButton("Cerrar",null).show();
    }
    private void restoreHiddenFolder(String value){
        try{
            Uri tree=Uri.parse(value);
            Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            Uri marker=null;
            try(Cursor cur=getContentResolver().query(children,new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                if(cur!=null)while(cur.moveToNext())if(".nomedia".equals(cur.getString(1))){marker=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(0));break;}
            }
            if(marker!=null)DocumentsContract.deleteDocument(getContentResolver(),marker);
            SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
            HashSet<String> hidden=new HashSet<>(prefs.getStringSet("uris",new HashSet<>()));hidden.remove(value);prefs.edit().putStringSet("uris",hidden).apply();
            Toast.makeText(this,"Carpeta restaurada. Android volverá a indexar sus fotografías.",Toast.LENGTH_LONG).show();loadPhotos();
        }catch(Exception e){Toast.makeText(this,"No se pudo restaurar la carpeta. Revisa los permisos.",Toast.LENGTH_LONG).show();}
    }
    private void about(){new AlertDialog.Builder(this).setTitle("Galería Propia").setMessage("Galería fotográfica local · Organizador en desarrollo\nInterfaz negro puro y carga optimizada de miniaturas.").setPositiveButton("Cerrar",null).show();}
    private void selectAll(){selected.clear();for(Photo p:photos)if(filter.isEmpty()||matches(p))selected.add(p.uri);adapter.notifyDataSetChanged();updateStatus();}
    private void showPeople(){
        List<SmartOrganizer.Person> people=smartOrganizer.getPeople();
        if(people.isEmpty()){
            new AlertDialog.Builder(this).setTitle("Personas")
                .setMessage("Todavía no hay rostros agrupados. Ejecuta primero el análisis del organizador inteligente.")
                .setPositiveButton("Cerrar",null).show();
            return;
        }
        String[] labels=new String[people.size()];
        for(int i=0;i<people.size();i++){
            SmartOrganizer.Person p=people.get(i);
            labels[i]=p.displayName()+" · "+p.photoCount+" fotografías";
        }
        new AlertDialog.Builder(this).setTitle("Personas detectadas")
            .setItems(labels,(dialog,which)->showPersonActions(people.get(which))).setNegativeButton("Cerrar",null).show();
    }
    private void showPersonActions(SmartOrganizer.Person person){
        String[] actions={"Ver fotografías","Asignar o cambiar nombre"};
        new AlertDialog.Builder(this).setTitle(person.displayName()+" · "+person.photoCount+" fotografías")
            .setItems(actions,(dialog,which)->{
                if(which==0){
                    history.push(new NavState(albumMode,filter));
                    personFilterId=person.id;
                    personFilterName=person.displayName();
                    activePersonUris=smartOrganizer.getPersonPhotoUris(person.id);
                    albumMode=false;filter="";
                    updateHeader();adapter.notifyDataSetChanged();
                }else{
                    EditText name=new EditText(this);
                    name.setSingleLine(true);name.setHint("Nombre de la persona");
                    name.setText(person.name);name.setTextColor(WHITE);
                    new AlertDialog.Builder(this).setTitle("Asignar nombre").setView(name)
                        .setPositiveButton("Guardar",(d,w)->{
                            String value=name.getText().toString().trim();
                            if(!value.isEmpty())smartOrganizer.renamePerson(person.id,value);
                            showPeople();
                        }).setNegativeButton("Cancelar",null).show();
                }
            }).setNegativeButton("Cerrar",null).show();
    }

    private void showIndexStatus(){
        int count=smartOrganizer.indexedCount();
        new AlertDialog.Builder(this).setTitle("Organizador inteligente")
            .setMessage("Fotografías analizadas: "+count+" de "+photos.size()+"\\n\\nEl análisis se realiza en este teléfono. Puedes buscar por contenido, color y presencia de rostros en las fotografías ya analizadas.")
            .setPositiveButton("Analizar ahora",(d,w)->startSmartIndex()).setNegativeButton("Cerrar",null).show();
    }
    private void startSmartIndex(){
        if(photos.isEmpty()){Toast.makeText(this,"No hay fotografías cargadas.",Toast.LENGTH_SHORT).show();return;}
        indexingTotal=photos.size();indexingDone=0;
        indexingDialog=new ProgressDialog(this);indexingDialog.setTitle("Organizador inteligente");
        indexingDialog.setMessage("Preparando análisis local…");indexingDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        indexingDialog.setMax(indexingTotal);indexingDialog.setProgress(0);indexingDialog.setCancelable(false);indexingDialog.show();
        analyzeNext(0);
    }
    private void analyzeNext(int index){
        if(isFinishing()||index>=photos.size()){
            if(indexingDialog!=null){indexingDialog.dismiss();indexingDialog=null;}
            adapter.notifyDataSetChanged();
            Toast.makeText(this,"Análisis terminado. Fotografías indexadas: "+smartOrganizer.indexedCount(),Toast.LENGTH_LONG).show();
            return;
        }
        Photo p=photos.get(index);
        if(smartOrganizer.isIndexed(p.uri.toString())){
            indexingDone++;if(indexingDialog!=null){indexingDialog.setProgress(indexingDone);indexingDialog.setMessage("Revisando "+indexingDone+" de "+indexingTotal);}
            main.post(()->analyzeNext(index+1));return;
        }
        if(indexingDialog!=null)indexingDialog.setMessage("Analizando "+(index+1)+" de "+indexingTotal+"…");
        smartOrganizer.analyze(p.uri,(ok,message)->main.post(()->{
            indexingDone++;if(indexingDialog!=null)indexingDialog.setProgress(indexingDone);
            analyzeNext(index+1);
        }));
    }
    private boolean matches(Photo p){
        if(filter==null||filter.trim().isEmpty())return true;
        if(filter.startsWith("bucket:"))return p.bucketId!=null&&p.bucketId.equals(filter.substring(7));
        String q=filter.toLowerCase(Locale.ROOT).trim();
        String[] terms=q.split("\\s+");
        for(String term:terms){
            int colon=term.indexOf(':');
            if(colon>0){
                String key=term.substring(0,colon),value=term.substring(colon+1);
                if("nombre".equals(key)||"name".equals(key)){
                    if(p.name==null||!p.name.toLowerCase(Locale.ROOT).contains(value))return false;
                }else if("carpeta".equals(key)||"album".equals(key)){
                    if(!p.folder.toLowerCase(Locale.ROOT).contains(value))return false;
                }else if("fecha".equals(key)||"date".equals(key)||"evento".equals(key)){
                    String day=new java.text.SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).format(new Date(p.date*1000));
                    if(!day.equals(value))return false;
                }else if("antes".equals(key)){
                    try{long t=new java.text.SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).parse(value).getTime()/1000;if(p.date>=t)return false;}catch(Exception e){return false;}
                }else if("despues".equals(key)){
                    try{long t=new java.text.SimpleDateFormat("yyyy-MM-dd",Locale.ROOT).parse(value).getTime()/1000;if(p.date<t)return false;}catch(Exception e){return false;}
                }else if("mayor".equals(key)){
                    long bytes=parseSize(value);if(bytes<0||p.size<=bytes)return false;
                }else if("menor".equals(key)){
                    long bytes=parseSize(value);if(bytes<0||p.size>=bytes)return false;
                }else if("contenido".equals(key)||"objeto".equals(key)||"ropa".equals(key)||"color".equals(key)||"rostros".equals(key)){
                    if(!smartOrganizer.matches(p.uri.toString(),key,value))return false;
                }else if("ubicacion".equals(key)||"gps".equals(key)){
                    if(!((p.location!=null&&p.location.toLowerCase(Locale.ROOT).contains(value))||smartOrganizer.matches(p.uri.toString(),"ubicacion",value)))return false;
                }else if("ancho".equals(key)){
                    try{if(p.width<Integer.parseInt(value))return false;}catch(Exception e){return false;}
                }else if("alto".equals(key)){
                    try{if(p.height<Integer.parseInt(value))return false;}catch(Exception e){return false;}
                }else if(!termMatches(p,term))return false;
            }else if(!termMatches(p,term))return false;
        }
        return true;
    }
    private boolean termMatches(Photo p,String term){
        return (p.name!=null&&p.name.toLowerCase(Locale.ROOT).contains(term))
            ||p.folder.toLowerCase(Locale.ROOT).contains(term);
    }
    private long parseSize(String value){
        try{
            String v=value.toUpperCase(Locale.ROOT).trim();
            long factor=1;
            if(v.endsWith("KB")){factor=1024;v=v.substring(0,v.length()-2);}
            else if(v.endsWith("MB")){factor=1024L*1024;v=v.substring(0,v.length()-2);}
            else if(v.endsWith("GB")){factor=1024L*1024*1024;v=v.substring(0,v.length()-2);}
            return (long)(Double.parseDouble(v)*factor);
        }catch(Exception e){return -1;}
    }
    private void showDetails(){
        if(selected.size()!=1){Toast.makeText(this,"Mantén pulsada una fotografía para seleccionarla.",Toast.LENGTH_SHORT).show();return;}
        Uri chosen=selected.iterator().next();Photo p=null;
        for(Photo item:photos)if(item.uri.equals(chosen)){p=item;break;}
        if(p==null)return;
        String details="Nombre: "+p.name+"\\nÁlbum: "+p.folder+"\\nFecha: "+DateFormat.getDateTimeInstance().format(new Date(p.date*1000))+"\\nTamaño: "+android.text.format.Formatter.formatShortFileSize(this,p.size);
        new AlertDialog.Builder(this).setTitle("Detalles de fotografía").setMessage(details).setPositiveButton("Cerrar",null).show();
    }
    private void shareSelected(){
        if(selected.isEmpty()){Toast.makeText(this,"Mantén pulsada una fotografía para seleccionarla.",Toast.LENGTH_SHORT).show();return;}
        Intent i=new Intent(Intent.ACTION_SEND_MULTIPLE);i.setType("image/*");i.putParcelableArrayListExtra(Intent.EXTRA_STREAM,new ArrayList<>(selected));i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(Intent.createChooser(i,"Compartir fotografías"));
    }
    private class PhotoAdapter extends BaseAdapter{
        @Override public int getCount(){return albumMode?albums.size():visiblePhotos.size();}
        @Override public Object getItem(int pos){return albumMode?albums.get(pos):visiblePhotos.get(pos);}
        @Override public long getItemId(int p){return p;}
        @Override public View getView(int pos,View convert,ViewGroup parent){
            FrameLayout cell=convert instanceof FrameLayout?(FrameLayout)convert:new FrameLayout(MainActivity.this);
            ImageView image;TextView label;
            if(cell.getChildCount()==0){image=new ImageView(MainActivity.this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);cell.addView(image,new FrameLayout.LayoutParams(-1,-1));
                label=text("",11,WHITE);label.setGravity(Gravity.BOTTOM);label.setPadding(8,24,6,7);label.setBackgroundColor(0x88000000);cell.addView(label,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));}
            image=(ImageView)cell.getChildAt(0);label=(TextView)cell.getChildAt(1);
            if(albumMode){
                Album a=albums.get(pos);label.setVisibility(View.VISIBLE);
                label.setText((selectedAlbums.contains(a.id)?"✓ ":"")+a.name+" · "+a.count);
                cell.setBackgroundColor(selectedAlbums.contains(a.id)?0xff164a46:BLACK);
                loadThumb(a.cover,image);
                cell.setOnClickListener(v->{
                    if(albumSelectionMode || !selectedAlbums.isEmpty()){
                        albumSelectionMode=true;
                        if(selectedAlbums.contains(a.id))selectedAlbums.remove(a.id);else selectedAlbums.add(a.id);
                        notifyDataSetChanged();updateStatus();
                    }else navigateTo(false,"bucket:"+a.id);
                });
                cell.setOnLongClickListener(v->{
                    albumSelectionMode=true;
                    if(selectedAlbums.contains(a.id))selectedAlbums.remove(a.id);else selectedAlbums.add(a.id);
                    notifyDataSetChanged();updateStatus();return true;
                });
            }else{
                Photo p=(Photo)getItem(pos);if(p==null)return cell;Uri uri=p.uri;
                label.setVisibility(View.GONE);
                loadThumb(uri,image);
                cell.setBackgroundColor(selected.contains(uri)?0xff164a46:BLACK);
                cell.setOnLongClickListener(v->{if(selected.contains(uri))selected.remove(uri);else selected.add(uri);updateStatus();notifyDataSetChanged();return true;});
                cell.setOnClickListener(v->{if(!selected.isEmpty()){if(selected.contains(uri))selected.remove(uri);else selected.add(uri);updateStatus();notifyDataSetChanged();}else{Intent i=new Intent(MainActivity.this,ViewerActivity.class);i.setData(uri);startActivity(i);}});
            }
            int width=Math.max(1,getResources().getDisplayMetrics().widthPixels/columns);cell.setLayoutParams(new GridView.LayoutParams(width,width));return cell;
        }
    }
    private void loadThumb(Uri uri,ImageView target){
        String key=uri.toString();target.setTag(key);Bitmap cached=cache.get(key);
        if(cached!=null){target.setImageBitmap(cached);return;}target.setImageDrawable(null);
        if(!pendingThumbs.add(key))return;
        try{
            loader.execute(()->{
                Bitmap b=null;
                try{
                    if(Build.VERSION.SDK_INT>=29)b=getContentResolver().loadThumbnail(uri,new android.util.Size(160,160),null);
                    else{android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();o.inSampleSize=4;try(java.io.InputStream in=getContentResolver().openInputStream(uri)){b=android.graphics.BitmapFactory.decodeStream(in,null,o);}}
                }catch(Exception ignored){}finally{pendingThumbs.remove(key);}
                if(b!=null){cache.put(key,b);Bitmap result=b;main.post(()->{if(key.equals(target.getTag()))target.setImageBitmap(result);});}
            });
        }catch(RejectedExecutionException full){pendingThumbs.remove(key);}
    }
    private static class NavState{final boolean albumMode;final String filter;NavState(boolean a,String f){albumMode=a;filter=f;}}
    private static class Photo{final Uri uri;final String name,folder,bucketId,location;final long date,size;final int width,height;Photo(Uri u,String n,long d,long s,String f,String b,int w,int h,String loc){uri=u;name=n;date=d;size=s;folder=f;bucketId=b;width=w;height=h;location=loc;}}
    private static class Album{final String id,name;final Uri cover;int count=0;Album(String i,String n,Uri u){id=i;name=n;cover=u;}}
}