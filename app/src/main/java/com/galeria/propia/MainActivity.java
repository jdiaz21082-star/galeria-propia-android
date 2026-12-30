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
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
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
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.Color;
import java.util.ArrayList;
import java.io.File;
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
import androidx.core.content.FileProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;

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
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(48*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){return value.getByteCount();}
    };
    private GridView grid;
    private TextView emptyState;
    private PhotoAdapter adapter;
    private TextView title,status,photosTab,videosTab,albumsTab;
    private boolean videoMode=false;
    private int lastImageCount=0,lastVideoCount=0,lastPermissionMask=0;
    private String volumeSummary="Sin consultar",imageQueryErrors="",videoQueryErrors="";
    private boolean albumMode=true,searchMode=false,albumSelectionMode=false,limitedNoticeShown=false,lastFullAccess=false;
    private boolean lastAllFilesAccess=false,allFilesPromptShown=false;
    private String filter="",sort="date";
    private boolean ascending=false;
    private int columns=4;
    private boolean folderGridView=true;
    private SharedPreferences viewPreferences;
    private ScaleGestureDetector scaleDetector;
    private static final int REQUEST=41;
    private static final int HIDE_FOLDER_REQUEST=42;
    private static final String PREFS="gallery_hidden_folders";
    private static final String VIEW_PREFS="gallery_view_settings";
    private String pendingFolderName="";
    private String scopedBucketId="";
    private long personFilterId=-1;
    private String personFilterName="";
    private HashSet<String> activePersonUris=new HashSet<>();

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        smartOrganizer=new SmartOrganizer(this);
        viewPreferences=getSharedPreferences(VIEW_PREFS,MODE_PRIVATE);
        sort=viewPreferences.getString("sort","date");
        ascending=viewPreferences.getBoolean("ascending",false);
        if(!viewPreferences.getBoolean("columns_default_v15",false)){viewPreferences.edit().putInt("columns",4).putBoolean("columns_default_v15",true).apply();}
        columns=Math.max(2,Math.min(7,viewPreferences.getInt("columns",4)));
        folderGridView=viewPreferences.getBoolean("folder_grid_view",true);
        getWindow().setStatusBarColor(BLACK); getWindow().setNavigationBarColor(BLACK);
        buildUi();
        lastFullAccess=hasFullMediaAccess();lastPermissionMask=mediaPermissionMask();lastAllFilesAccess=hasAllFilesAccess();
        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                int next=columns+(d.getScaleFactor()<1?1:-1);
                if(albumMode)return false;
                columns=Math.max(2,Math.min(7,next));
                viewPreferences.edit().putInt("columns",columns).apply();
                grid.setNumColumns(columns); adapter.notifyDataSetChanged(); return true;
            }
        });
        if(hasPermission()){
            loadPhotos();showLimitedAccessNotice();
            if(Build.VERSION.SDK_INT>=30&&!hasAllFilesAccess())showAllFilesAccessPrompt();
        }else requestGalleryPermissions();
    }
    @Override protected void onResume(){
        super.onResume();
        boolean full=hasFullMediaAccess();int mask=mediaPermissionMask();boolean all=hasAllFilesAccess();
        if(full!=lastFullAccess||mask!=lastPermissionMask||all!=lastAllFilesAccess){
            lastFullAccess=full;lastPermissionMask=mask;lastAllFilesAccess=all;
            if(hasPermission())loadPhotos();
        }
        if(Build.VERSION.SDK_INT>=30&&!all)allFilesPromptShown=false;
    }
    @Override protected void onDestroy(){super.onDestroy();loader.shutdownNow();catalogLoader.shutdownNow();if(smartOrganizer!=null){smartOrganizer.closeModels();smartOrganizer.close();}}
    private int mediaPermissionMask(){
        if(Build.VERSION.SDK_INT>=33){
            int mask=0;
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED)mask|=1;
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED)mask|=2;
            if(Build.VERSION.SDK_INT>=34&&checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED)mask|=4;
            return mask;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED?1:0;
    }
    private boolean hasAllFilesAccess(){return Build.VERSION.SDK_INT>=30&&Environment.isExternalStorageManager();}
    private boolean hasFullMediaAccess(){
        if(hasAllFilesAccess())return true;
        if(Build.VERSION.SDK_INT>=33)
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED;
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
    }
    private boolean hasPermission(){
        if(hasAllFilesAccess())return true;
        if(Build.VERSION.SDK_INT>=34)
            return hasFullMediaAccess()
                || checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED;
        if(Build.VERSION.SDK_INT>=33)
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED;
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED;
    }
    private void showLimitedAccessNotice(){
        if(Build.VERSION.SDK_INT<33 || hasFullMediaAccess() || limitedNoticeShown)return;
        limitedNoticeShown=true;
        new AlertDialog.Builder(this).setTitle("Acceso limitado a fotografías y videos")
            .setMessage("Android está permitiendo que Galería Propia vea solo parte de tus archivos multimedia. Para ver toda la biblioteca, activa los permisos de fotografías y videos en los ajustes de la aplicación.")
            .setPositiveButton("Abrir ajustes",(d,w)->{
                Intent intent=new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:"+getPackageName()));
                startActivity(intent);
            }).setNegativeButton("Ahora no",null).show();
    }
    private void showAllFilesAccessPrompt(){
        if(Build.VERSION.SDK_INT<30||hasAllFilesAccess()||allFilesPromptShown||isFinishing())return;
        allFilesPromptShown=true;
        new AlertDialog.Builder(this).setTitle("Acceso completo al almacenamiento")
            .setMessage("Para localizar carpetas y fotografías que Android no entrega a la galería mediante MediaStore, Galería Propia puede usar el permiso especial «Administrar todos los archivos». La aplicación lo utilizará para explorar y leer archivos multimedia; el escaneo no modificará ni eliminará fotografías originales. Este permiso es amplio y Android lo concede desde Ajustes.")
            .setPositiveButton("Abrir configuración",(d,w)->{
                try{Intent i=new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName()));startActivity(i);}
                catch(Exception e){try{startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));}catch(Exception ignored){Toast.makeText(this,"No se pudo abrir la configuración del permiso.",Toast.LENGTH_LONG).show();}}
            }).setNegativeButton("Ahora no",null).show();
    }
    private void requestGalleryPermissions(){
        if(Build.VERSION.SDK_INT>=34)
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},REQUEST);
        else if(Build.VERSION.SDK_INT>=33)
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO},REQUEST);
        else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},REQUEST);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==REQUEST&&hasPermission()){loadPhotos();showLimitedAccessNotice();if(Build.VERSION.SDK_INT>=30&&!hasAllFilesAccess())showAllFilesAccessPrompt();}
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
        title=text("Carpetas",23,WHITE);bar.addView(title,new LinearLayout.LayoutParams(0,52,1));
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
        View line=new View(this);line.setBackgroundColor(0xff242424);root.addView(line,new LinearLayout.LayoutParams(-1,1));
        status=text("Cargando fotografías…",12,MUTED);status.setPadding(16,6,16,6);
        status.setOnClickListener(v->{if(Build.VERSION.SDK_INT>=30&&!hasAllFilesAccess()){allFilesPromptShown=false;showAllFilesAccessPrompt();}else if(!hasFullMediaAccess()){limitedNoticeShown=false;showLimitedAccessNotice();}});
        root.addView(status);
        FrameLayout content=new FrameLayout(this);
        grid=new GridView(this);grid.setBackgroundColor(BLACK);grid.setNumColumns(columns);grid.setVerticalSpacing(2);grid.setHorizontalSpacing(2);grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setClipToPadding(false);grid.setPadding(2,2,2,2);
        adapter=new PhotoAdapter();grid.setAdapter(adapter);
        // Each recycled cell owns its click handlers. This is the proven
        // AdapterView pattern used by the working 0.16.0 build; do not route
        // album taps through GridView's item dispatch.
        grid.setOnTouchListener((v,e)->{scaleDetector.onTouchEvent(e);return false;});
        emptyState=text("No hay elementos para mostrar.",16,MUTED);emptyState.setGravity(Gravity.CENTER);emptyState.setPadding(28,20,28,20);
        content.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        content.addView(emptyState,new FrameLayout.LayoutParams(-1,-1));
        grid.setEmptyView(emptyState);
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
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
    private void setVideoMode(){
        if(!videoMode || albumMode || !filter.isEmpty())history.push(captureNavState());
        albumMode=false;videoMode=true;filter="";scopedBucketId="";personFilterId=-1;personFilterName="";activePersonUris.clear();
        selected.clear();selectedAlbums.clear();albumSelectionMode=false;updateHeader();adapter.notifyDataSetChanged();
    }
    private void navigateTo(boolean albumsMode,String newFilter){
        if(this.albumMode!=albumsMode || this.videoMode || !this.filter.equals(newFilter)){
            history.push(captureNavState());
        }
        this.albumMode=albumsMode;this.videoMode=false;this.filter=newFilter;
        scopedBucketId=newFilter!=null&&newFilter.startsWith("bucket:")?newFilter.substring(7):"";
        personFilterId=-1;personFilterName="";activePersonUris.clear();selected.clear();selectedAlbums.clear();albumSelectionMode=false;
        updateHeader();adapter.notifyDataSetChanged();
    }
    private NavState captureNavState(){
        int first=grid==null?0:grid.getFirstVisiblePosition();
        View child=grid==null?null:grid.getChildAt(0);
        int top=child==null?0:child.getTop();
        return new NavState(albumMode,videoMode,filter,scopedBucketId,first,top);
    }
    private void restoreNavState(NavState previous){
        albumMode=previous.albumMode;videoMode=previous.videoMode;filter=previous.filter;scopedBucketId=previous.bucketId;
        updateHeader();adapter.notifyDataSetChanged();
        if(grid!=null)grid.post(()->grid.setSelectionFromTop(Math.max(0,Math.min(previous.firstVisible,Math.max(0,adapter.getCount()-1))),previous.topOffset));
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
            if(!history.isEmpty()){restoreNavState(history.pop());return;}
            updateHeader();adapter.notifyDataSetChanged();return;
        }
        if(!history.isEmpty()){
            restoreNavState(history.pop());return;
        }
        if(albumMode){super.onBackPressed();return;}
        if(videoMode){videoMode=false;updateHeader();adapter.notifyDataSetChanged();return;}
        if(!filter.isEmpty()){filter="";updateHeader();adapter.notifyDataSetChanged();return;}
        super.onBackPressed();
    }
    private void updateHeader(){
        if(grid!=null)grid.setNumColumns(albumMode?2:columns);
        rebuildVisiblePhotos();
        title.setText(personFilterId>=0?personFilterName:(albumMode?"Carpetas":(videoMode?"Vídeos":"Fotografías")));
        updateStatus();
    }
    private void updateStatus(){
        if(status==null)return;
        if(albumMode)status.setText(albums.size()+" carpetas · "+lastImageCount+" fotos · "+lastVideoCount+" videos"+(albumSelectionMode?" · Selección activada":"")+(selectedAlbums.isEmpty()?"":" · "+selectedAlbums.size()+" seleccionados"));
        else status.setText(visiblePhotos.size()+" elementos"+(videoMode?" · videos":" · fotografías")+(selected.isEmpty()?"":" · "+selected.size()+" seleccionados"));
        if(emptyState!=null)emptyState.setText(filter!=null&&!filter.isEmpty()?"No se encontraron resultados para: "+filter:(albumMode?"No hay carpetas para mostrar.":"No hay fotografías para mostrar."));
    }

    private boolean handleGridItemLongClick(int position){
        if(albumMode){
            if(position<0||position>=albums.size())return true;
            Album a=albums.get(position);albumSelectionMode=true;
            if(selectedAlbums.contains(a.id))selectedAlbums.remove(a.id);else selectedAlbums.add(a.id);
            adapter.notifyDataSetChanged();updateStatus();return true;
        }
        if(position<0||position>=visiblePhotos.size())return true;
        Uri uri=visiblePhotos.get(position).uri;
        if(selected.contains(uri))selected.remove(uri);else selected.add(uri);
        updateStatus();adapter.notifyDataSetChanged();return true;
    }
    private void handleAlbumClick(Album tapped){
        if(tapped==null||tapped.id==null)return;
        // Adapter cells can outlive a catalogue refresh for one layout pass.
        // Resolve the tap against the current catalogue by stable album ID,
        // rather than silently dropping it because the Java object was replaced.
        Album a=null;
        for(Album candidate:albums)if(tapped.id.equals(candidate.id)){a=candidate;break;}
        if(a==null){Toast.makeText(this,"La carpeta ya no está en la lista. Actualiza la biblioteca.",Toast.LENGTH_SHORT).show();return;}
        if(albumSelectionMode||!selectedAlbums.isEmpty()){
            albumSelectionMode=true;
            if(selectedAlbums.contains(a.id))selectedAlbums.remove(a.id);else selectedAlbums.add(a.id);
            adapter.notifyDataSetChanged();updateStatus();
        }else navigateTo(false,"bucket:"+a.id);
    }
    private void handlePhotoClick(Photo tapped){
        if(tapped==null||tapped.uri==null)return;
        // Resolve by URI instead of object identity: recycled cells may briefly
        // retain a Photo from the previous adapter snapshot after a refresh.
        Photo p=null;
        for(Photo candidate:visiblePhotos)if(tapped.uri.equals(candidate.uri)){p=candidate;break;}
        if(p==null)for(Photo candidate:photos)if(tapped.uri.equals(candidate.uri)){p=candidate;break;}
        if(p==null){Toast.makeText(this,"No se pudo localizar el archivo seleccionado. Actualiza la biblioteca.",Toast.LENGTH_SHORT).show();return;}
        Uri uri=p.uri;
        if(!selected.isEmpty()){
            if(selected.contains(uri))selected.remove(uri);else selected.add(uri);
            updateStatus();adapter.notifyDataSetChanged();return;
        }
        if(p.isVideo){
            Intent i=new Intent(Intent.ACTION_VIEW);i.setDataAndType(externalShareUri(uri),"video/*");i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try{startActivity(Intent.createChooser(i,"Reproducir video"));}catch(Exception e){Toast.makeText(this,"No se encontró un reproductor compatible.",Toast.LENGTH_SHORT).show();}
            return;
        }
        Intent i=new Intent(this,ViewerActivity.class);i.setData(uri);
        // Pass the exact visible objects to the viewer; never rebuild this folder
        // from a second, independent MediaStore query.
        final int window=160;int selectedIndex=0;ArrayList<Photo> imageList=new ArrayList<>();
        for(Photo item:visiblePhotos)if(!item.isVideo)imageList.add(item);
        selectedIndex=0;
        for(int n=0;n<imageList.size();n++)if(imageList.get(n).uri.equals(uri)){selectedIndex=n;break;}
        int start=Math.max(0,Math.min(selectedIndex-window/2,Math.max(0,imageList.size()-window)));
        int end=Math.min(imageList.size(),start+window);
        ArrayList<String> sequence=new ArrayList<>(end-start);int current=0;
        for(int n=start;n<end;n++){if(n==selectedIndex)current=n-start;sequence.add(imageList.get(n).uri.toString());}
        i.putStringArrayListExtra("photo_sequence",sequence);i.putExtra("photo_index",current);
        startActivity(i);
    }

    private void loadPhotos(){
        status.setText("Leyendo fotografías y videos de todas las unidades…");
        catalogLoader.execute(()->{
            ArrayList<Photo> found=new ArrayList<>();
            java.util.LinkedHashMap<String,Album> albumMap=new java.util.LinkedHashMap<>();
            StringBuilder imageErrors=new StringBuilder(),videoErrors=new StringBuilder();
            java.util.LinkedHashSet<String> volumes=new java.util.LinkedHashSet<>();
            if(Build.VERSION.SDK_INT>=29){
                try{volumes.addAll(MediaStore.getExternalVolumeNames(this));}
                catch(Exception e){imageErrors.append("No se pudieron enumerar unidades: ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());}
            }else volumes.add("external");
            if(volumes.isEmpty()&&Build.VERSION.SDK_INT>=29)volumes.add(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            int imageCount=0,videoCount=0;
            for(String volume:volumes){
                try{
                    Uri imageUri=Build.VERSION.SDK_INT>=29?MediaStore.Images.Media.getContentUri(volume):MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                    imageCount+=readMediaCollection(imageUri,volume,false,found,albumMap);
                }catch(Exception e){if(imageErrors.length()>0)imageErrors.append("\n");imageErrors.append(volume).append(": ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());}
                try{
                    Uri videoUri=Build.VERSION.SDK_INT>=29?MediaStore.Video.Media.getContentUri(volume):MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                    videoCount+=readMediaCollection(videoUri,volume,true,found,albumMap);
                }catch(Exception e){if(videoErrors.length()>0)videoErrors.append("\n");videoErrors.append(volume).append(": ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());}
            }
            if(hasAllFilesAccess()){
                int[] extra=scanSharedStorage(found,albumMap);
                imageCount+=extra[0];videoCount+=extra[1];
            }
            ArrayList<Album> foundAlbums=new ArrayList<>(albumMap.values());
            final int images=imageCount,videos=videoCount;
            final String volumesText=volumes.toString();
            final String imgErr=imageErrors.toString(),vidErr=videoErrors.toString();
            main.post(()->{
                photos.clear();photos.addAll(found);albums.clear();albums.addAll(foundAlbums);
                applySort();
                lastImageCount=images;lastVideoCount=videos;volumeSummary=volumesText;
                imageQueryErrors=imgErr;videoQueryErrors=vidErr;
                selected.retainAll(photoUris());applySort();rebuildVisiblePhotos();updateStatus();adapter.notifyDataSetChanged();
                if(!imgErr.isEmpty()||!vidErr.isEmpty())Toast.makeText(this,"La biblioteca se cargó con advertencias. Consulta Diagnóstico de biblioteca.",Toast.LENGTH_LONG).show();
            });
        });
    }

    private int readMediaCollection(Uri collection,String volume,boolean isVideo,
            ArrayList<Photo> found,java.util.LinkedHashMap<String,Album> albumMap) throws Exception {
        ArrayList<String> columns=new ArrayList<>();
        columns.add(MediaStore.MediaColumns._ID);
        columns.add(MediaStore.MediaColumns.DISPLAY_NAME);
        columns.add(MediaStore.MediaColumns.DATE_ADDED);
        columns.add(MediaStore.MediaColumns.DATE_TAKEN);
        columns.add(MediaStore.MediaColumns.SIZE);
        columns.add(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME);
        columns.add(MediaStore.Images.ImageColumns.BUCKET_ID);
        columns.add(MediaStore.MediaColumns.WIDTH);
        columns.add(MediaStore.MediaColumns.HEIGHT);
        if(!isVideo){columns.add(MediaStore.Images.ImageColumns.LATITUDE);columns.add(MediaStore.Images.ImageColumns.LONGITUDE);}
        if(Build.VERSION.SDK_INT>=29)columns.add(MediaStore.MediaColumns.RELATIVE_PATH);
        int count=0;
        try(Cursor c=getContentResolver().query(collection,columns.toArray(new String[0]),null,null,MediaStore.MediaColumns.DATE_ADDED+" DESC")){
            if(c==null)throw new IllegalStateException("MediaStore devolvió un cursor nulo");
            int id=c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int name=c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int date=c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED);
            int taken=c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN);
            int size=c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
            int bucket=c.getColumnIndex(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME);
            int bid=c.getColumnIndex(MediaStore.Images.ImageColumns.BUCKET_ID);
            int width=c.getColumnIndex(MediaStore.MediaColumns.WIDTH);
            int height=c.getColumnIndex(MediaStore.MediaColumns.HEIGHT);
            int lat=isVideo?-1:c.getColumnIndex(MediaStore.Images.ImageColumns.LATITUDE);
            int lon=isVideo?-1:c.getColumnIndex(MediaStore.Images.ImageColumns.LONGITUDE);
            int relative=c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
            while(c.moveToNext()){
                Uri uri=ContentUris.withAppendedId(collection,c.getLong(id));
                String folder=bucket>=0?c.getString(bucket):null;
                if(folder==null||folder.trim().isEmpty())folder="Otras fotografías";
                String relativePath=relative>=0&&!c.isNull(relative)?c.getString(relative):"";
                String rawBucket=bid>=0&&!c.isNull(bid)?c.getString(bid):null;
                // RELATIVE_PATH is more reliable than BUCKET_ID on Android 10+,
                // especially when OEM/SD-card providers report inconsistent bucket hashes.
                String key=(!relativePath.isEmpty()?"volume:"+volume+":path:"+relativePath
                    :(rawBucket!=null&&!rawBucket.trim().isEmpty()
                        ?"volume:"+volume+":bucket:"+rawBucket
                        :"volume:"+volume+":folder:"+folder));
                String location=(lat>=0&&lon>=0&&!c.isNull(lat)&&!c.isNull(lon))?c.getString(lat)+","+c.getString(lon):"";
                long takenDate=taken>=0&&!c.isNull(taken)?c.getLong(taken):0;
                long addedDate=date>=0&&!c.isNull(date)?c.getLong(date):0;
                long fileSize=size>=0&&!c.isNull(size)?c.getLong(size):0;
                String displayName=c.isNull(name)?"":c.getString(name);
                Photo item=new Photo(uri,displayName,(takenDate>0?takenDate/1000:addedDate),fileSize,folder,key,
                    width>=0&&!c.isNull(width)?c.getInt(width):0,height>=0&&!c.isNull(height)?c.getInt(height):0,relativePath,location,isVideo);
                found.add(item);count++;
                Album album=albumMap.get(key);
                if(album==null){album=new Album(key,folder,isVideo?null:uri,relativePath);albumMap.put(key,album);}
                album.items.add(item);
                if(!isVideo){if(album.cover==null)album.cover=uri;if(album.covers.size()<4&&!album.covers.contains(uri))album.covers.add(uri);}
                album.count++;
            }
        }
        return count;
    }

    private int[] scanSharedStorage(ArrayList<Photo> found,java.util.LinkedHashMap<String,Album> albumMap){
        // Index the MediaStore catalogue by stable folder identity + filename.
        // When direct storage access finds the same item, replace its provider URI
        // with a local file URI so the viewer reads the actual file, not a stale
        // or partially granted MediaStore handle.
        java.util.HashMap<String,Integer> known=new java.util.HashMap<>();
        for(int i=0;i<found.size();i++){Photo p=found.get(i);known.put(p.bucketId+"|"+p.name,i);}
        java.util.LinkedHashMap<String,File> roots=new java.util.LinkedHashMap<>();
        try{File primary=Environment.getExternalStorageDirectory();if(primary!=null)roots.put("external_primary",primary);}catch(Exception ignored){}
        if(Build.VERSION.SDK_INT>=30){
            try{StorageManager manager=(StorageManager)getSystemService(STORAGE_SERVICE);if(manager!=null)for(StorageVolume volume:manager.getStorageVolumes()){
                File directory=volume.getDirectory();if(directory==null)continue;
                String id=volume.isPrimary()?"external_primary":(volume.getUuid()==null?"external":volume.getUuid());
                roots.put(id,directory);
            }}catch(Exception ignored){}
        }
        int images=0,videos=0;
        for(java.util.Map.Entry<String,File> entry:roots.entrySet()){
            File root=entry.getValue();if(root==null||!root.isDirectory()||!root.canRead())continue;
            int before=found.size();scanDirectory(root,root,entry.getKey(),0,known,found,albumMap);
            for(int n=before;n<found.size();n++){if(found.get(n).isVideo)videos++;else images++;}
        }
        return new int[]{images,videos};
    }
    private void scanDirectory(File directory,File root,String volume,int depth,java.util.Map<String,Integer> known,
            ArrayList<Photo> found,java.util.LinkedHashMap<String,Album> albumMap){
        if(depth>40||directory==null||!directory.isDirectory()||!directory.canRead())return;
        String folderName=directory.getName();
        if(depth>0&&folderName.startsWith("."))return;
        try{String rel=root.toPath().relativize(directory.toPath()).toString().replace(File.separatorChar,'/');
            if(rel.equals("Android/data")||rel.startsWith("Android/data/")||rel.equals("Android/obb")||rel.startsWith("Android/obb/"))return;
        }catch(Exception ignored){}
        File[] children=directory.listFiles();if(children==null)return;
        for(File child:children)if(child.isFile()&&".nomedia".equalsIgnoreCase(child.getName()))return;
        for(File child:children){
            if(child.isDirectory()){scanDirectory(child,root,volume,depth+1,known,found,albumMap);continue;}
            if(!child.isFile()||!child.canRead())continue;
            String name=child.getName();int dot=name.lastIndexOf('.');if(dot<1)continue;
            String ext=name.substring(dot+1).toLowerCase(Locale.ROOT);
            boolean video=isVideoExtension(ext),image=isImageExtension(ext);if(!video&&!image)continue;
            try{
                String relativeParent=root.toPath().relativize(child.getParentFile().toPath()).toString().replace(File.separatorChar,'/');
                if(!relativeParent.isEmpty())relativeParent+="/";
                String key="volume:"+volume+":path:"+relativeParent;
                String identity=key+"|"+name;
                Uri uri=Uri.fromFile(child);
                Integer existing=known.get(identity);
                if(existing!=null&&existing>=0&&existing<found.size()){
                    Photo previous=found.get(existing);
                    if(!"file".equalsIgnoreCase(previous.uri.getScheme())){
                        Photo replacement=new Photo(uri,previous.name,previous.date,previous.size,previous.folder,
                            previous.bucketId,previous.width,previous.height,previous.relativePath,previous.location,previous.isVideo);
                        found.set(existing,replacement);
                        Album currentAlbum=albumMap.get(previous.bucketId);
                        if(currentAlbum!=null){
                            int itemIndex=currentAlbum.items.indexOf(previous);
                            if(itemIndex>=0)currentAlbum.items.set(itemIndex,replacement);
                            if(previous.uri.equals(currentAlbum.cover))currentAlbum.cover=uri;
                            for(int coverIndex=0;coverIndex<currentAlbum.covers.size();coverIndex++)
                                if(previous.uri.equals(currentAlbum.covers.get(coverIndex)))currentAlbum.covers.set(coverIndex,uri);
                        }
                    }
                    continue;
                }
                Photo item=new Photo(uri,name,child.lastModified()/1000L,child.length(),
                    child.getParentFile().getName().isEmpty()?"Almacenamiento":child.getParentFile().getName(),key,0,0,relativeParent,"",video);
                known.put(identity,found.size());found.add(item);
                Album album=albumMap.get(key);
                if(album==null){album=new Album(key,item.folder,video?null:uri,relativeParent);albumMap.put(key,album);}
                album.items.add(item);album.count++;
                if(!video){if(album.cover==null)album.cover=uri;if(album.covers.size()<4&&!album.covers.contains(uri))album.covers.add(uri);}
            }catch(Exception ignored){}
        }
    }
    private boolean isVideoExtension(String ext){return java.util.Arrays.asList("mp4","m4v","3gp","3gpp","mkv","webm","mov","avi","wmv","mpeg","mpg","ts","mts","m2ts","flv").contains(ext);}
    private boolean isImageExtension(String ext){return java.util.Arrays.asList("jpg","jpeg","png","webp","gif","bmp","heic","heif","avif","tif","tiff","dng","raw","arw","cr2","cr3","nef","nrw","orf","rw2","pef","srw","jxl").contains(ext);}

    private void showLibraryDiagnostics(){
        int directFiles=0,providerUris=0;
        for(Photo photo:photos){if("file".equalsIgnoreCase(photo.uri.getScheme()))directFiles++;else providerUris++;}
        String message="Fotografías encontradas: "+lastImageCount
            +"\nVideos encontrados: "+lastVideoCount
            +"\nCarpetas: "+albums.size()
            +"\nUnidades consultadas: "+volumeSummary
            +"\n\nPermiso de fotos: "+(Build.VERSION.SDK_INT<33?"Incluido en almacenamiento":(checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED?"Concedido":"No concedido"))
            +"\nPermiso de videos: "+(Build.VERSION.SDK_INT<33?"Incluido en almacenamiento":(checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED?"Concedido":"No concedido"))
            +"\nPermiso especial «Administrar todos los archivos»: "+(hasAllFilesAccess()?"ACTIVO":"NO ACTIVO")
            +"\nArchivos con ruta local directa: "+directFiles
            +"\nArchivos abiertos mediante MediaStore: "+providerUris
            +"\n\nErrores al consultar fotos: "+(imageQueryErrors.isEmpty()?"Ninguno":imageQueryErrors)
            +"\n\nErrores al consultar videos: "+(videoQueryErrors.isEmpty()?"Ninguno":videoQueryErrors)
            +"\n\nEl escaneo directo de carpetas solo se ejecuta cuando el permiso especial está ACTIVO.";
        new AlertDialog.Builder(this).setTitle("Diagnóstico de biblioteca").setMessage(message)
            .setPositiveButton("Actualizar biblioteca",(d,w)->loadPhotos()).setNegativeButton("Cerrar",null).show();
    }
    private HashSet<Uri> photoUris(){HashSet<Uri>s=new HashSet<>();for(Photo p:photos)s.add(p.uri);return s;}
    private void rebuildVisiblePhotos(){
        visiblePhotos.clear();
        if(albumMode)return;
        if(!scopedBucketId.isEmpty()){
            Album selectedAlbum=null;
            for(Album a:albums)if(scopedBucketId.equals(a.id)){selectedAlbum=a;break;}
            // The album owns the exact Photo objects collected while MediaStore
            // was read. Opening it no longer depends on reconstructing a match
            // from BUCKET_ID or RELATIVE_PATH after the tap.
            // Build the folder from the authoritative catalogue first. The
            // album's cached list is merged afterward to retain items supplied
            // by providers whose bucket metadata differs from the folder key.
            java.util.LinkedHashMap<String,Photo> folderItems=new java.util.LinkedHashMap<>();
            for(Photo p:photos)if(scopedBucketId.equals(p.bucketId))
                folderItems.put(p.uri.toString(),p);
            if(selectedAlbum!=null)for(Photo p:selectedAlbum.items)
                folderItems.putIfAbsent(p.uri.toString(),p);
            visiblePhotos.addAll(folderItems.values());
            if(visiblePhotos.isEmpty()&&selectedAlbum!=null){
                for(Photo p:photos)if(p.folder.equalsIgnoreCase(selectedAlbum.name))visiblePhotos.add(p);
            }
        }else{
            for(Photo p:photos){
                boolean typeMatches=personFilterId>=0?!p.isVideo:(videoMode?p.isVideo:!p.isVideo);
                boolean queryMatches=filter.isEmpty()||filter.startsWith("bucket:")||matches(p);
                if(typeMatches&&(personFilterId>=0?activePersonUris.contains(p.uri.toString()):queryMatches))visiblePhotos.add(p);
            }
        }
        if(!scopedBucketId.isEmpty()&&visiblePhotos.isEmpty()){
            String folder=scopedBucketId;
            for(Album a:albums)if(scopedBucketId.equals(a.id)){folder=a.name;break;}
            Toast.makeText(this,"No se encontraron archivos dentro de la carpeta «"+folder+"».",Toast.LENGTH_LONG).show();
        }
    }
    private void applySort(){
        Comparator<Album> albumComparator=Comparator.comparing(a->a.name==null?"":a.name.toLowerCase(Locale.ROOT));
        if("name".equals(sort))Collections.sort(albums,albumComparator);
        else if("size".equals(sort))Collections.sort(albums,(a,b)->Integer.compare(b.count,a.count));
        Comparator<Photo> comp;
        if("name".equals(sort))comp=Comparator.comparing(p->p.name==null?"":p.name.toLowerCase(Locale.ROOT));
        else if("size".equals(sort))comp=Comparator.comparingLong(p->p.size);
        else comp=Comparator.comparingLong(p->p.date);
        if(!ascending)comp=comp.reversed();Collections.sort(photos,comp);
        for(Album album:albums)Collections.sort(album.items,comp);
    }
    private void showMainMenu(View anchor){
        PopupMenu pm=new PopupMenu(this,anchor);
        String[] items={"Fotografías","Videos","Álbumes","Buscar","Organizador inteligente: analizar fotos","Personas","Estado del organizador","Diagnóstico de biblioteca","Auditar carpeta DCIM (Shizuku)","Recuperación avanzada (Shizuku)","Ordenar","Tamaño de miniaturas","Actualizar","Acerca de","Conceder acceso completo al almacenamiento"};
        for(int i=0;i<items.length;i++)pm.getMenu().add(0,i,i,items[i]);
        pm.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 0:setMode(false);return true;case 1:setVideoMode();return true;case 2:setMode(true);return true;case 3:showSearch();return true;case 4:startSmartIndex();return true;case 5:showPeople();return true;case 6:showIndexStatus();return true;case 7:showLibraryDiagnostics();return true;case 8:startActivityForResult(new Intent(this,DcimAuditActivity.class),44);return true;case 9:startActivityForResult(new Intent(this,NomediaRecoveryActivity.class),43);return true;case 10:showSort(anchor);return true;case 11:chooseColumns();return true;case 12:loadPhotos();return true;case 13:about();return true;case 14:allFilesPromptShown=false;showAllFilesAccessPrompt();return true;}return false;});
        pm.show();
    }
    private void showOptions(View anchor){
        PopupMenu pm=new PopupMenu(this,anchor);
        if(albumMode){
            pm.getMenu().add((folderGridView?"✓ ":"")+"Vista en cuadrícula (2×2)").setOnMenuItemClickListener(i->{folderGridView=!folderGridView;viewPreferences.edit().putBoolean("folder_grid_view",folderGridView).apply();adapter.notifyDataSetChanged();return true;});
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
        String[] options={"Fecha (más recientes primero)","Fecha (más antiguas primero)","Nombre (A–Z)","Tamaño / cantidad"};
        new AlertDialog.Builder(this).setTitle(albumMode?"Ordenar carpetas":"Ordenar fotografías").setItems(options,(d,w)->{
            if(w<2){sort="date";ascending=w==1;}else if(w==2){sort="name";ascending=true;}else{sort="size";ascending=false;}
            viewPreferences.edit().putString("sort",sort).putBoolean("ascending",ascending).apply();
            applySort();adapter.notifyDataSetChanged();updateStatus();
        }).show();
    }
    private void chooseColumns(){
        String[] opts={"2 columnas","3 columnas","4 columnas","5 columnas","6 columnas","7 columnas"};
        new AlertDialog.Builder(this).setTitle("Tamaño de miniaturas").setSingleChoiceItems(opts,columns-2,(d,w)->{columns=w+2;viewPreferences.edit().putInt("columns",columns).apply();grid.setNumColumns(albumMode?2:columns);adapter.notifyDataSetChanged();d.dismiss();}).setNegativeButton("Cancelar",null).show();
    }
    private void showSearch(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("Ej.: rojo, playa, nombre:foto, fecha:2026-12-30");input.setInputType(InputType.TYPE_CLASS_TEXT);input.setTextColor(WHITE);input.setHintTextColor(MUTED);input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        String scope=scopedBucketId.isEmpty()?"La búsqueda abarcará toda la biblioteca.":"La búsqueda se limitará a esta carpeta: "+folderNameForBucket(scopedBucketId)+".";
        new AlertDialog.Builder(this).setTitle("Buscar fotografías").setMessage(scope+" Para colores u objetos se analizarán únicamente las fotos de este ámbito y se mostrará el avance.")
            .setView(input).setPositiveButton("Buscar",(d,w)->runSearch(input.getText().toString().trim().toLowerCase(Locale.ROOT)))
            .setNeutralButton("Limpiar",(d,w)->{filter=scopedBucketId.isEmpty()?"":"bucket:"+scopedBucketId;albumMode=false;videoMode=false;rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();})
            .setNegativeButton("Cancelar",null).show();
    }
    private String folderNameForBucket(String bucketId){
        for(Album album:albums)if(bucketId.equals(album.id))return album.name;
        for(Photo photo:photos)if(bucketId.equals(photo.bucketId))return photo.folder;
        return "carpeta seleccionada";
    }
    private ArrayList<Photo> searchCandidates(){
        ArrayList<Photo> candidates=new ArrayList<>();
        for(Photo photo:photos)if(!photo.isVideo&&(scopedBucketId.isEmpty()||scopedBucketId.equals(photo.bucketId)))candidates.add(photo);
        return candidates;
    }
    private boolean needsVisualSearchIndex(String query){
        if(query==null||query.isEmpty())return false;
        for(String term:query.split("\\s+")){
            int colon=term.indexOf(':');
            if(colon<=0)return true;
            String key=term.substring(0,colon);
            if("contenido".equals(key)||"objeto".equals(key)||"ropa".equals(key)||"color".equals(key)||"rostros".equals(key))return true;
        }
        return false;
    }
    private void runSearch(String query){
        if(query==null||query.trim().isEmpty()){Toast.makeText(this,"Escribe algo para buscar.",Toast.LENGTH_SHORT).show();return;}
        searchCancelled=false;
        ArrayList<Photo> candidates=searchCandidates();
        if(candidates.isEmpty()){
            filter=query;albumMode=false;videoMode=false;rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();
            Toast.makeText(this,"Esta carpeta no contiene fotografías para buscar.",Toast.LENGTH_LONG).show();return;
        }
        if(!needsVisualSearchIndex(query)){
            status.setText("Buscando en "+candidates.size()+" fotografías…");
            filter=query;albumMode=false;videoMode=false;personFilterId=-1;personFilterName="";activePersonUris.clear();
            rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();
            Toast.makeText(this,visiblePhotos.size()+" resultados en "+(scopedBucketId.isEmpty()?"la biblioteca":folderNameForBucket(scopedBucketId))+".",Toast.LENGTH_LONG).show();
            return;
        }
        indexingTotal=candidates.size();indexingDone=0;
        indexingDialog=new ProgressDialog(this);indexingDialog.setTitle("Buscando fotografías");
        indexingDialog.setMessage("Preparando análisis local de "+indexingTotal+" fotografías…");indexingDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        indexingDialog.setMax(Math.max(1,indexingTotal));indexingDialog.setProgress(0);indexingDialog.setCancelable(true);
        indexingDialog.setButton(ProgressDialog.BUTTON_NEGATIVE,"Cancelar",(dialog,which)->{searchCancelled=true;});
        indexingDialog.setOnCancelListener(dialog->{searchCancelled=true;indexingDialog=null;status.setText("Búsqueda cancelada.");});
        indexingDialog.show();
        analyzeForSearch(candidates,0,query);
    }
    private boolean searchCancelled=false;
    private void analyzeForSearch(ArrayList<Photo> candidates,int index,String query){
        if(searchCancelled||isFinishing()){
            if(indexingDialog!=null){indexingDialog.dismiss();indexingDialog=null;}
            return;
        }
        if(index>=candidates.size()){
            if(indexingDialog!=null){indexingDialog.dismiss();indexingDialog=null;}
            filter=query;albumMode=false;videoMode=false;personFilterId=-1;personFilterName="";activePersonUris.clear();
            rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();
            Toast.makeText(this,visiblePhotos.size()+" resultados en "+(scopedBucketId.isEmpty()?"la biblioteca":folderNameForBucket(scopedBucketId))+".",Toast.LENGTH_LONG).show();
            return;
        }
        Photo p=candidates.get(index);
        indexingDone++;
        if(indexingDialog!=null&&indexingDialog.isShowing()){
            indexingDialog.setProgress(indexingDone);
            indexingDialog.setMessage("Analizando "+(scopedBucketId.isEmpty()?"biblioteca":folderNameForBucket(scopedBucketId))+": "+indexingDone+" de "+indexingTotal+" fotografías");
        }
        boolean indexed=false;
        try{indexed=smartOrganizer.isIndexed(p.uri.toString());}catch(Exception ignored){}
        if(indexed){main.post(()->analyzeForSearch(candidates,index+1,query));return;}
        try{
            smartOrganizer.analyze(p.uri,(ok,message)->main.post(()->analyzeForSearch(candidates,index+1,query)));
        }catch(Exception e){main.post(()->analyzeForSearch(candidates,index+1,query));}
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
        if(requestCode==44){if(resultCode==RESULT_OK)loadPhotos();return;}
        if(requestCode==43){if(resultCode==RESULT_OK)loadPhotos();return;}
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
    private void selectAll(){selected.clear();for(Photo p:visiblePhotos)selected.add(p.uri);adapter.notifyDataSetChanged();updateStatus();}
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
                    history.push(captureNavState());
                    personFilterId=person.id;
                    personFilterName=person.displayName();scopedBucketId="";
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
            .setMessage("Fotografías analizadas: "+count+" de "+lastImageCount+"\\n\\nEl análisis se realiza en este teléfono. Puedes buscar por contenido, color y presencia de rostros en las fotografías ya analizadas.")
            .setPositiveButton("Analizar ahora",(d,w)->startSmartIndex()).setNegativeButton("Cerrar",null).show();
    }
    private void startSmartIndex(){
        if(lastImageCount==0){Toast.makeText(this,"No hay fotografías cargadas.",Toast.LENGTH_SHORT).show();return;}
        indexingTotal=lastImageCount;indexingDone=0;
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
        if(p.isVideo){main.post(()->analyzeNext(index+1));return;}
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
            }else if(!termMatches(p,term)
                    &&!smartOrganizer.matches(p.uri.toString(),"color",term)
                    &&!smartOrganizer.matches(p.uri.toString(),"contenido",term))return false;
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
        String details="Nombre: "+p.name+"\\nÁlbum: "+p.folder+"\\nTipo: "+(p.isVideo?"Video":"Fotografía")+"\\nFecha: "+DateFormat.getDateTimeInstance().format(new Date(p.date*1000))+"\\nTamaño: "+android.text.format.Formatter.formatShortFileSize(this,p.size);
        new AlertDialog.Builder(this).setTitle("Detalles del archivo").setMessage(details).setPositiveButton("Cerrar",null).show();
    }
    private Uri externalShareUri(Uri uri){
        if(uri==null||!"file".equals(uri.getScheme()))return uri;
        return FileProvider.getUriForFile(this,getPackageName()+".files",new File(uri.getPath()));
    }
    private void shareSelected(){
        if(selected.isEmpty()){Toast.makeText(this,"Mantén pulsada una fotografía para seleccionarla.",Toast.LENGTH_SHORT).show();return;}
        ArrayList<Uri> streams=new ArrayList<>();for(Uri uri:selected)try{streams.add(externalShareUri(uri));}catch(Exception ignored){}
        if(streams.isEmpty()){Toast.makeText(this,"No se pudieron preparar los archivos seleccionados.",Toast.LENGTH_SHORT).show();return;}
        Intent i=new Intent(Intent.ACTION_SEND_MULTIPLE);i.setType("*/*");i.putParcelableArrayListExtra(Intent.EXTRA_STREAM,streams);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(Intent.createChooser(i,"Compartir archivos"));
    }
    private class PhotoAdapter extends BaseAdapter{
        @Override public int getCount(){return albumMode?albums.size():visiblePhotos.size();}
        @Override public Object getItem(int pos){return albumMode?albums.get(pos):visiblePhotos.get(pos);}
        @Override public boolean hasStableIds(){return true;}
        @Override public long getItemId(int pos){
            Object item=getItem(pos);
            String key=item instanceof Album?"A:"+((Album)item).id:"P:"+((Photo)item).uri.toString();
            return key.hashCode();
        }
        @Override public View getView(int pos,View convert,ViewGroup parent){
            FrameLayout cell=convert instanceof FrameLayout?(FrameLayout)convert:new FrameLayout(MainActivity.this);
            ImageView image;TextView label;GridLayout mosaic;
            if(cell.getChildCount()==0){
                image=new ImageView(MainActivity.this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setClickable(false);image.setFocusable(false);cell.addView(image,new FrameLayout.LayoutParams(-1,-1));
                mosaic=new GridLayout(MainActivity.this);mosaic.setColumnCount(2);mosaic.setRowCount(2);mosaic.setClickable(false);mosaic.setFocusable(false);cell.addView(mosaic,new FrameLayout.LayoutParams(-1,-1));
                label=text("",11,WHITE);label.setGravity(Gravity.BOTTOM);label.setPadding(8,24,6,7);label.setBackgroundColor(0x88000000);label.setClickable(false);label.setFocusable(false);cell.addView(label,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            }
            image=(ImageView)cell.getChildAt(0);mosaic=(GridLayout)cell.getChildAt(1);label=(TextView)cell.getChildAt(2);
            // Attach handlers to the actual recycled cell. Image, mosaic,
            // tiles and label remain non-clickable so every tap reaches it.
            cell.setEnabled(true);cell.setFocusable(false);
            final Object boundItem=getItem(pos);
            cell.setTag(boundItem);
            cell.setOnClickListener(v->{
                Object bound=v.getTag();
                if(bound instanceof Album)handleAlbumClick((Album)bound);
                else if(bound instanceof Photo)handlePhotoClick((Photo)bound);
            });
            cell.setOnLongClickListener(v->{
                Object bound=v.getTag();
                if(bound instanceof Album){
                    Album a=(Album)bound;if(!albums.contains(a))return true;
                    albumSelectionMode=true;
                    if(selectedAlbums.contains(a.id))selectedAlbums.remove(a.id);else selectedAlbums.add(a.id);
                    adapter.notifyDataSetChanged();updateStatus();return true;
                }
                if(bound instanceof Photo){
                    Photo p=(Photo)bound;if(!visiblePhotos.contains(p))return true;
                    if(selected.contains(p.uri))selected.remove(p.uri);else selected.add(p.uri);
                    updateStatus();adapter.notifyDataSetChanged();return true;
                }
                return true;
            });
            if(albumMode){
                Album a=albums.get(pos);label.setVisibility(View.VISIBLE);image.setVisibility(View.GONE);
                label.setText((selectedAlbums.contains(a.id)?"✓ ":"")+a.name+" · "+a.count);
                cell.setBackgroundColor(selectedAlbums.contains(a.id)?0xff164a46:BLACK);
                mosaic.setClickable(false);mosaic.setFocusable(false);
                if(folderGridView){
                    mosaic.setVisibility(View.VISIBLE);
                    while(mosaic.getChildCount()<4){int tileIndex=mosaic.getChildCount();ImageView tile=new ImageView(MainActivity.this);tile.setScaleType(ImageView.ScaleType.CENTER_CROP);tile.setClickable(false);tile.setFocusable(false);GridLayout.LayoutParams glp=new GridLayout.LayoutParams(GridLayout.spec(tileIndex/2,1,1f),GridLayout.spec(tileIndex%2,1,1f));glp.width=0;glp.height=0;glp.setMargins(1,1,1,1);mosaic.addView(tile,glp);}
                    for(int t=0;t<4;t++){ImageView tile=(ImageView)mosaic.getChildAt(t);if(t<a.covers.size()){tile.setVisibility(View.VISIBLE);loadThumb(a.covers.get(t),tile);}else{tile.setVisibility(View.INVISIBLE);}}
                }else{mosaic.setVisibility(View.GONE);image.setVisibility(View.VISIBLE);if(a.cover!=null)loadThumb(a.cover,image);}
            }else{
                mosaic.setVisibility(View.GONE);image.setVisibility(View.VISIBLE);
                Photo p=(Photo)getItem(pos);if(p==null)return cell;Uri uri=p.uri;
                label.setVisibility(p.isVideo?View.VISIBLE:View.GONE);
                if(p.isVideo){label.setText("▶  VÍDEO");label.setBackgroundColor(0x99000000);}
                loadThumb(uri,image);
                cell.setBackgroundColor(selected.contains(uri)?0xff164a46:BLACK);
            }
            int effectiveColumns=albumMode?2:columns;
            int available=Math.max(1,parent.getWidth()-parent.getPaddingLeft()-parent.getPaddingRight()-(effectiveColumns-1)*grid.getHorizontalSpacing());
            int cellSize=Math.max(1,available/effectiveColumns);
            cell.setLayoutParams(new GridView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,cellSize));return cell;
        }
    }
    private void loadThumb(Uri uri,ImageView target){
        // A recycled cell gets a new request; Glide cancels the previous request
        // and only delivers the bitmap to the ImageView bound to this URI.
        target.setTag(uri.toString());
        Glide.with(target)
            .asBitmap()
            .load(uri)
            .override(768,768)
            .centerCrop()
            .dontAnimate()
            .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
            .into(target);
    }
    private static class NavState{final boolean albumMode,videoMode;final String filter,bucketId;final int firstVisible,topOffset;NavState(boolean a,boolean v,String f,String b,int first,int top){albumMode=a;videoMode=v;filter=f;bucketId=b==null?"":b;firstVisible=first;topOffset=top;}}
    private static class Photo{final Uri uri;final String name,folder,bucketId,relativePath,location;final long date,size;final int width,height;final boolean isVideo;Photo(Uri u,String n,long d,long s,String f,String b,int w,int h,String path,String loc,boolean video){uri=u;name=n;date=d;size=s;folder=f;bucketId=b;width=w;height=h;relativePath=path==null?"":path;location=loc;isVideo=video;}}
    private static class Album{final String id,name,relativePath;final ArrayList<Photo> items=new ArrayList<>();Uri cover;final ArrayList<Uri> covers=new ArrayList<>(4);int count=0;Album(String i,String n,Uri u,String path){id=i;name=n;cover=u;relativePath=path==null?"":path;if(u!=null)covers.add(u);}}
}