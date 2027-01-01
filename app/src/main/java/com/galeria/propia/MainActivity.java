package com.galeria.propia;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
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
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

public class MainActivity extends Activity {
    private static final int BLACK=Color.BLACK, WHITE=Color.WHITE, MUTED=0xffaaaaaa, ACCENT=0xffa52cff;
    private final ArrayList<Photo> photos=new ArrayList<>();
    private final ArrayList<Photo> visiblePhotos=new ArrayList<>();
    private final ArrayList<Album> albums=new ArrayList<>();
    private final ArrayList<Folder> folders=new ArrayList<>();
    private final ArrayList<Object> folderRows=new ArrayList<>();
    private final HashSet<Uri> selected=new HashSet<>();
    private final HashSet<String> selectedFolderIds=new HashSet<>();
    private final ArrayList<String> pendingHideFolderIds=new ArrayList<>();
    private int pendingHideIndex=0;
    private final ArrayDeque<NavState> history=new ArrayDeque<>();
    private final ExecutorService scanExecutor=Executors.newSingleThreadExecutor();
    private final ExecutorService transferExecutor=Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor thumbnailExecutor=new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(96),r->{Thread t=new Thread(r,"gallery-thumbnail");t.setPriority(Thread.NORM_PRIORITY-1);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final java.util.Set<String> pendingThumbs=ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String,java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<ImageView>>> thumbnailTargets=new ConcurrentHashMap<>();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(24*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){return value.getByteCount();}
    };
    private RecyclerView grid;
    private PhotoAdapter adapter;
    private android.widget.ProgressBar transferProgress;
    private TextView title,status,photosTab,albumsTab,foldersTab;
    private boolean albumMode=false,folderMode=true;
    private int lastPermissionState=0;
    private String filter="",sort="name";
    private boolean folderAscending=true,albumAscending=true;
    private String activeAlbumId=null;
    // Folder navigation is independent from album navigation.
    private String activeFolderId=null;
    private boolean ascending=true;
    private int columns=3;
    // Preserve the exact folder-list viewport while a folder is open.
    private int savedFolderScrollPosition=0;
    private int savedFolderScrollOffset=0;
    private boolean dragSelecting=false;
    private ScaleGestureDetector scaleDetector;
    private static final int REQUEST=41;
    private static final int HIDE_FOLDER_REQUEST=42;
    private static final int PICK_DESTINATION=43, DELETE_REQUEST=44, RENAME_REQUEST=45;
    private String pendingTransfer="";
    private final ArrayList<Uri> pendingTransferUris=new ArrayList<>();
    private static final String PREFS="gallery_hidden_folders";
    private String pendingFolderName="";
    private boolean transferRunning=false,transferAwaitingDelete=false;
    private Uri pendingRenameUri=null;
    private String pendingRenameName=null;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setStatusBarColor(BLACK); getWindow().setNavigationBarColor(BLACK);
        buildUi();
        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                if(folderMode){((GridLayoutManager)grid.getLayoutManager()).setSpanCount(2);return true;}
                int next=columns+(d.getScaleFactor()<1?1:-1);
                columns=Math.max(2,Math.min(7,next)); ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(columns); adapter.notifyDataSetChanged(); return true;
            }
        });
        lastPermissionState=mediaPermissionState();
        if(lastPermissionState!=0)loadPhotos(); else requestMediaPermissions();
    }
    @Override protected void onDestroy(){super.onDestroy();scanExecutor.shutdownNow();transferExecutor.shutdownNow();thumbnailExecutor.shutdownNow();pendingThumbs.clear();thumbnailTargets.clear();cache.evictAll();}
    private String permission(){return Build.VERSION.SDK_INT>=33?Manifest.permission.READ_MEDIA_IMAGES:Manifest.permission.READ_EXTERNAL_STORAGE;}
    private int mediaPermissionState(){
        int state=0;
        if(Build.VERSION.SDK_INT>=34){
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED)state|=1;
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED)state|=2;
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED)state|=4;
        }else if(Build.VERSION.SDK_INT>=33){
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)==PackageManager.PERMISSION_GRANTED)state|=1;
            if(checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)==PackageManager.PERMISSION_GRANTED)state|=2;
        }else if(checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED)state|=8;
        return state;
    }
    private boolean hasPermission(){return mediaPermissionState()!=0;}
    private void requestMediaPermissions(){
        if(Build.VERSION.SDK_INT>=34)requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},REQUEST);
        else if(Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO},REQUEST);
        else requestPermissions(new String[]{permission()},REQUEST);
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==REQUEST){
            lastPermissionState=mediaPermissionState();
            if(lastPermissionState!=0)loadPhotos();
            else Toast.makeText(this,"Autoriza el acceso a imágenes o videos para continuar.",Toast.LENGTH_LONG).show();
        }
    }
    @Override protected void onResume(){
        super.onResume();
        int permissionState=mediaPermissionState();
        if(permissionState!=lastPermissionState){
            lastPermissionState=permissionState;
            if(permissionState!=0)loadPhotos();
            else{
                photos.clear();visiblePhotos.clear();albums.clear();folders.clear();selected.clear();
                if(adapter!=null)adapter.notifyDataSetChanged();
                updateStatus();
            }
        }
    }

    private android.graphics.drawable.LayerDrawable eloriaProgressDrawable(){
        android.graphics.drawable.GradientDrawable track=new android.graphics.drawable.GradientDrawable();
        track.setColor(0xff242424);track.setCornerRadius(8f);
        android.graphics.drawable.GradientDrawable fill=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xffff3f9b,0xffa52cff,0xffff8a00,0xff315bff});
        fill.setCornerRadius(8f);
        android.graphics.drawable.LayerDrawable layers=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{track,new android.graphics.drawable.ClipDrawable(fill,Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        layers.setId(0,android.R.id.background);layers.setId(1,android.R.id.progress);return layers;
    }

    private TextView text(String value,int size,int color){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    private void buildUi(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BLACK);
        LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(16,8,12,8);
        TextView menu=text("☰",27,WHITE);bar.addView(menu,new LinearLayout.LayoutParams(60,60));
        menu.setOnClickListener(v->showMainMenu(menu));
        title=text("ELORIA",23,WHITE);title.setTypeface(null,android.graphics.Typeface.BOLD);bar.addView(title,new LinearLayout.LayoutParams(0,60,1));
        TextView search=text("⌕",30,WHITE);
        LinearLayout.LayoutParams searchLp=new LinearLayout.LayoutParams(56,60);
        searchLp.rightMargin=12;
        bar.addView(search,searchLp);
        search.setGravity(Gravity.CENTER);
        search.setOnClickListener(v->showSearch());
        TextView more=text("⋮",28,WHITE);
        LinearLayout.LayoutParams moreLp=new LinearLayout.LayoutParams(56,60);
        bar.addView(more,moreLp);
        more.setGravity(Gravity.CENTER);
        more.setOnClickListener(v->showOptions(more));
        root.addView(bar);
        View brandLine=new View(this);
        android.graphics.drawable.GradientDrawable brandGradient=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xffff3f9b,0xffa52cff,0xffff8a00,0xff315bff});
        brandLine.setBackground(brandGradient);
        root.addView(brandLine,new LinearLayout.LayoutParams(-1,3));
        // La pantalla principal muestra únicamente CARPETAS; las fotos se abren al entrar en una carpeta.
        folderMode=true;albumMode=false;activeAlbumId=null;activeFolderId=null;
        View line=new View(this);line.setBackgroundColor(0xff242424);root.addView(line,new LinearLayout.LayoutParams(-1,1));
        status=text("Cargando fotografías…",12,MUTED);status.setPadding(16,6,16,6);root.addView(status);
        transferProgress=new android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        transferProgress.setMax(100);transferProgress.setProgress(0);transferProgress.setProgressDrawable(eloriaProgressDrawable());transferProgress.setVisibility(View.GONE);
        transferProgress.setPadding(16,0,16,0);
        root.addView(transferProgress,new LinearLayout.LayoutParams(-1,8));
        grid=new RecyclerView(this);grid.setBackgroundColor(BLACK);grid.setClipToPadding(false);grid.setPadding(2,2,2,2);
        GridLayoutManager layoutManager=new GridLayoutManager(this,folderMode?2:columns);
        layoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup(){
            @Override public int getSpanSize(int position){return folderMode&&position<folderRows.size()&&folderRows.get(position) instanceof String?2:1;}
        });
        grid.setLayoutManager(layoutManager);
        grid.setItemAnimator(null);
        adapter=new PhotoAdapter();grid.setAdapter(adapter);
        grid.setOnTouchListener((v,e)->{scaleDetector.onTouchEvent(e);return false;});
        grid.addOnItemTouchListener(new SelectionDragListener());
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
    private void setMode(boolean albumsMode){
        history.clear();
        folderMode=false;
        activeFolderId=null;
        ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(columns);
        navigateTo(albumsMode,"");
    }
    private void setFolderMode(){
        history.clear();
        albumMode=false;
        folderMode=true;
        ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(2);
        filter="";
        activeAlbumId=null;
        activeFolderId=null;
        selected.clear();
        rebuildVisiblePhotos();
        updateHeader();
        adapter.notifyDataSetChanged();
    }
    private void navigateTo(boolean albumsMode,String newFilter){
        if(this.albumMode!=albumsMode || !this.filter.equals(newFilter)){
            history.push(new NavState(this.albumMode,this.folderMode,this.filter,this.activeAlbumId));
        }
        this.albumMode=albumsMode;this.filter=newFilter;this.activeAlbumId=null;selected.clear();
        rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();
    }
    @Override public void onBackPressed(){
        if(!selectedFolderIds.isEmpty()){
            selectedFolderIds.clear();adapter.notifyDataSetChanged();updateStatus();return;
        }
        if(!selected.isEmpty()){
            selected.clear();adapter.notifyDataSetChanged();updateStatus();return;
        }
        if(activeFolderId!=null){
            activeFolderId=null;
            folderMode=true;
            ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(2);
            albumMode=false;
            activeAlbumId=null;
            filter="";
            rebuildVisiblePhotos();
            updateHeader();
            adapter.notifyDataSetChanged();
            restoreFolderListPosition();
            return;
        }
        if(!history.isEmpty()){
            NavState previous=history.pop();albumMode=previous.albumMode;folderMode=previous.folderMode;filter=previous.filter;activeAlbumId=previous.albumId;
            activeFolderId=null;
            rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();return;
        }
        if(albumMode){albumMode=false;filter="";activeAlbumId=null;rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();return;}
        if(activeAlbumId!=null){activeAlbumId=null;rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();return;}
        if(!filter.isEmpty()){filter="";rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();return;}
        super.onBackPressed();
    }
    private void updateHeader(){
        String folderTitle=null;
        if(activeFolderId!=null){for(Folder f:folders)if(activeFolderId.equals(f.id)){folderTitle=f.displayName;break;}}
        title.setText(activeFolderId!=null?(folderTitle==null?"Carpeta":folderTitle):"ELORIA");
        updateStatus();
    }
    private void updateStatus(){
        if(status==null)return;
        String value;
        if(folderMode)value=folders.size()+" carpetas";
        else if(activeFolderId!=null)value=visiblePhotos.size()+" fotografías en carpeta";
        else if(albumMode)value=albums.size()+" álbumes";
        else if(activeAlbumId!=null)value=visiblePhotos.size()+" fotografías en álbum";
        else value=photos.size()+" fotografías";
        if(folderMode&&!selectedFolderIds.isEmpty())status.setText(selectedFolderIds.size()+"/"+folders.size()+" carpetas seleccionadas");
        else status.setText(selected.isEmpty()?value:(selected.size()+"/"+visiblePhotos.size()+" seleccionadas"));
    }
    private void openAlbum(Album album){
        history.push(new NavState(albumMode,folderMode,filter,activeAlbumId));
        albumMode=false;folderMode=false;filter="";activeAlbumId=album.id;activeFolderId=null;selected.clear();
        rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();
    }
    private void rebuildVisiblePhotos(){
        visiblePhotos.clear();
        for(Photo p:photos){
            if(activeFolderId!=null&&!activeFolderId.equals(p.folderId))continue;
            if(activeAlbumId!=null&&!activeAlbumId.equals(p.bucketId))continue;
            if(!filter.isEmpty()&&!matches(p))continue;
            visiblePhotos.add(p);
        }
    }

    private void showCatalogProgress(int value,int total,String label){
        main.post(()->{if(isFinishing()||isDestroyed()||transferRunning)return;transferProgress.setIndeterminate(false);transferProgress.setMax(Math.max(1,total));transferProgress.setProgress(Math.min(value,Math.max(1,total)));transferProgress.setVisibility(View.VISIBLE);status.setText(label+" · "+Math.min(value,total)+" de "+total);});
    }
    private void loadPhotos(){
        status.setText("Cargando catálogo…");
        transferProgress.setIndeterminate(false);transferProgress.setMax(100);transferProgress.setProgress(0);transferProgress.setVisibility(View.VISIBLE);
        adapter.notifyDataSetChanged();
        scanExecutor.execute(()->{
          try{
            ArrayList<Photo> found=new ArrayList<>();
            ArrayList<Album> foundAlbums=new ArrayList<>();
            java.util.LinkedHashMap<String,Album> albumMap=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,Folder> folderMap=new java.util.LinkedHashMap<>();
            HashSet<String> hiddenFolderPrefixes=hiddenFolderPrefixes();
            java.util.Set<String> volumes;
            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q){
                try{volumes=MediaStore.getExternalVolumeNames(this);}
                catch(Exception e){volumes=java.util.Collections.singleton(MediaStore.VOLUME_EXTERNAL_PRIMARY);}
            }else{
                volumes=java.util.Collections.singleton("external");
            }
            for(String volumeName:volumes){
                Uri collection=Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q
                    ? MediaStore.Images.Media.getContentUri(volumeName)
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                String[] projection={
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_ADDED,
                    MediaStore.Images.Media.SIZE,
                    MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                    MediaStore.Images.Media.BUCKET_ID,
                    MediaStore.Images.Media.DATA,
                    (Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q?MediaStore.MediaColumns.RELATIVE_PATH:MediaStore.Images.Media.DATA)
                };
                try(Cursor c=getContentResolver().query(collection,projection,null,null,MediaStore.Images.Media.DATE_ADDED+" DESC")){
                    if(c==null)continue;
                    final int imageTotal=c.getCount();showCatalogProgress(0,imageTotal,"Leyendo imágenes");int imageDone=0;
                    int id=c.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
                    int name=c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME);
                    int date=c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED);
                    int size=c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE);
                    int bucket=c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
                    int bid=c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID);
                    int data=c.getColumnIndex(MediaStore.Images.Media.DATA);
                    int rel=Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q?c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH):-1;
                    while(c.moveToNext()){
                        imageDone++;if(imageDone==imageTotal||imageDone%20==0)showCatalogProgress(imageDone,imageTotal,"Leyendo imágenes");
                        String folder=c.getString(bucket);
                        if(folder==null||folder.isEmpty())folder="Otras fotografías";
                        String rawBucket=c.getString(bid);
                        if(rawBucket==null)rawBucket=folder;
                        String albumKey=volumeName+"::"+rawBucket;
                        Uri uri=ContentUris.withAppendedId(collection,c.getLong(id));
                        String path=data>=0?c.getString(data):null;
                        String relative=rel>=0?c.getString(rel):null;
                        if(relative==null||relative.isEmpty()){
                            if(path!=null){int slash=path.lastIndexOf("/");relative=slash>0?path.substring(0,slash+1):"";}else relative=folder+"/";
                        }
                        String folderKey=volumeName+"::"+relative;
                        if(isHiddenFolderKey(folderKey,hiddenFolderPrefixes))continue;
                        Photo ph=new Photo(uri,c.getString(name),c.getLong(date),c.getLong(size),folder,albumKey,volumeName,path,folderKey,false);
                        found.add(ph);
                        Folder folderEntry=folderMap.get(folderKey);
                        if(folderEntry==null){String clean=relative.endsWith("/")?relative.substring(0,relative.length()-1):relative;int slash=clean.lastIndexOf("/");String display=slash>=0?clean.substring(slash+1):clean;if(display.isEmpty())display=folder;folderEntry=new Folder(folderKey,volumeName+" / "+relative,display,uri);folderMap.put(folderKey,folderEntry);}
                        folderEntry.count++;
                        Album a=albumMap.get(albumKey);
                        if(a==null){a=new Album(albumKey,folder,uri);albumMap.put(albumKey,a);}
                        a.count++;
                    }
                }catch(Exception volumeError){
                    android.util.Log.w("GaleriaPropia","No se pudo consultar el volumen de imágenes "+volumeName,volumeError);
                }
                Uri videoCollection=Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q?MediaStore.Video.Media.getContentUri(volumeName):MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                String[] vp=Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q
                    ?new String[]{MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.DATE_ADDED,MediaStore.Video.Media.SIZE,MediaStore.Video.Media.BUCKET_DISPLAY_NAME,MediaStore.Video.Media.BUCKET_ID,MediaStore.Video.Media.DATA,MediaStore.MediaColumns.RELATIVE_PATH}
                    :new String[]{MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.DATE_ADDED,MediaStore.Video.Media.SIZE,MediaStore.Video.Media.BUCKET_DISPLAY_NAME,MediaStore.Video.Media.BUCKET_ID,MediaStore.Video.Media.DATA};
                try(Cursor c=getContentResolver().query(videoCollection,vp,null,null,MediaStore.Video.Media.DATE_ADDED+" DESC")){
                    if(c!=null){
                        final int videoTotal=c.getCount();showCatalogProgress(0,videoTotal,"Leyendo videos");int videoDone=0;
                        int id=c.getColumnIndexOrThrow(MediaStore.Video.Media._ID),name=c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME);
                        int date=c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED),size=c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE);
                        int bucket=c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME),bid=c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID);
                        int data=c.getColumnIndex(MediaStore.Video.Media.DATA),rel=Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q?c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH):-1;
                        while(c.moveToNext()){
                            videoDone++;if(videoDone==videoTotal||videoDone%20==0)showCatalogProgress(videoDone,videoTotal,"Leyendo videos");
                            String folder=c.getString(bucket);if(folder==null||folder.isEmpty())folder="Otros videos";
                            String rawBucket=c.getString(bid);if(rawBucket==null)rawBucket=folder;
                            String albumKey=volumeName+"::"+rawBucket;Uri uri=ContentUris.withAppendedId(videoCollection,c.getLong(id));
                            String path=data>=0?c.getString(data):null;String relative=rel>=0?c.getString(rel):null;
                            if(relative==null||relative.isEmpty()){if(path!=null){int slash=path.lastIndexOf("/");relative=slash>0?path.substring(0,slash+1):"";}else relative=folder+"/";}
                            String folderKey=volumeName+"::"+relative;
                            if(isHiddenFolderKey(folderKey,hiddenFolderPrefixes))continue;
                            found.add(new Photo(uri,c.getString(name),c.getLong(date),c.getLong(size),folder,albumKey,volumeName,path,folderKey,true));
                            Folder fe=folderMap.get(folderKey);
                            if(fe==null){String clean=relative.endsWith("/")?relative.substring(0,relative.length()-1):relative;int slash=clean.lastIndexOf("/");String display=slash>=0?clean.substring(slash+1):clean;if(display.isEmpty())display=folder;fe=new Folder(folderKey,volumeName+" / "+relative,display,uri);folderMap.put(folderKey,fe);}
                            fe.count++;Album al=albumMap.get(albumKey);if(al==null){al=new Album(albumKey,folder,uri);albumMap.put(albumKey,al);}al.count++;
                        }
                    }
                }catch(Exception videoError){android.util.Log.w("GaleriaPropia","No se pudo consultar el volumen de videos "+volumeName,videoError);}
            }
            // Unificar fotos y videos para las cuatro vistas previas de cada carpeta.
            // El catálogo combinado se ordena por fecha para evitar que las fotos oculten los videos.
            for(Folder folder : folderMap.values()) folder.previews.clear();
            found.sort((left,right)->Long.compare(right.date,left.date));
            for(Photo item : found){
                Folder folder=folderMap.get(item.folderId);
                if(folder!=null && folder.previews.size()<4) folder.previews.add(item.uri);
            }
            foundAlbums.addAll(albumMap.values());
            ArrayList<Folder> foundFolders=new ArrayList<>(folderMap.values());
            // Stable order prevents the first visible folder from changing between scans.
            foundFolders.sort(Comparator.comparing((Folder f)->f.displayName.toLowerCase(Locale.ROOT)));
            ArrayList<Photo> result=found;
            ArrayList<Album> albumResult=foundAlbums;
            ArrayList<Folder> folderResult=foundFolders;
            main.post(()->{
                if(isFinishing()||isDestroyed())return;
                photos.clear();photos.addAll(result);
                albums.clear();albums.addAll(albumResult);applyAlbumSort();
                folders.clear();folders.addAll(folderResult);applyFolderSort();rebuildFolderRows();
                selected.retainAll(photoUris());
                applySort();rebuildVisiblePhotos();
                transferProgress.setProgress(100);transferProgress.setVisibility(View.GONE);
                updateStatus();adapter.notifyDataSetChanged();
                android.util.Log.i("GaleriaPropia","Catálogo listo: fotos="+photos.size()+" carpetas="+folders.size());
            });
          }catch(Exception scanError){
            android.util.Log.e("GaleriaPropia","Falló la carga del catálogo",scanError);
            main.post(()->{
                if(isFinishing()||isDestroyed())return;
                transferProgress.setVisibility(View.GONE);status.setText("No se pudo completar la carga. Usa Actualizar para reintentar.");
                adapter.notifyDataSetChanged();
            });
          }
        });
    }
    private HashSet<String> hiddenFolderPrefixes(){
        HashSet<String> prefixes=new HashSet<>();
        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        for(String value:prefs.getStringSet("uris",new HashSet<>())){
            try{
                String documentId=DocumentsContract.getTreeDocumentId(Uri.parse(value));
                int colon=documentId.indexOf(':');
                if(colon<0)continue;
                String volume=documentId.substring(0,colon);
                if("primary".equalsIgnoreCase(volume))volume="external_primary";
                String relative=documentId.substring(colon+1);
                if(!relative.isEmpty()&&!relative.endsWith("/"))relative+="/";
                prefixes.add(volume+"::"+relative);
            }catch(Exception ignored){}
        }
        prefixes.addAll(prefs.getStringSet("dcim_hidden_paths",new HashSet<>()));
        return prefixes;
    }
    private boolean isHiddenFolderKey(String folderKey,HashSet<String> prefixes){
        for(String prefix:prefixes)if(folderKey.startsWith(prefix))return true;
        return false;
    }

    private HashSet<Uri> photoUris(){HashSet<Uri>s=new HashSet<>();for(Photo p:photos)s.add(p.uri);return s;}
    private void applySort(){
        Comparator<Photo> comp;
        if("name".equals(sort))comp=Comparator.comparing(p->p.name==null?"":p.name.toLowerCase(Locale.ROOT));
        else if("size".equals(sort))comp=Comparator.comparingLong(p->p.size);
        else comp=Comparator.comparingLong(p->p.date);
        if(!ascending)comp=comp.reversed();
        Collections.sort(photos,comp);
        rebuildVisiblePhotos();
    }
    private String folderVolumeId(Folder folder){
        int split=folder.id.indexOf("::");return split>0?folder.id.substring(0,split):"external_primary";
    }
    private boolean isPhoneVolume(String volume){return "external_primary".equalsIgnoreCase(volume)||"external".equalsIgnoreCase(volume);}
    private String externalVolumeLabel(String volume){
        try{
            android.os.storage.StorageManager manager=(android.os.storage.StorageManager)getSystemService(STORAGE_SERVICE);
            if(manager!=null)for(android.os.storage.StorageVolume storage:manager.getStorageVolumes()){
                String uuid=storage.getUuid();
                if(uuid!=null&&uuid.equalsIgnoreCase(volume))return storage.getDescription(this);
            }
        }catch(Exception ignored){}
        return "Dispositivo externo";
    }
    private void rebuildFolderRows(){
        folderRows.clear();String previous=null;
        for(Folder folder:folders){
            String volume=folderVolumeId(folder);
            if(!volume.equals(previous)){
                folderRows.add(isPhoneVolume(volume)?"ALMACENAMIENTO DEL TELÉFONO":"ALMACENAMIENTO EXTERNO · "+externalVolumeLabel(volume));
                previous=volume;
            }
            folderRows.add(folder);
        }
    }
    private void applyFolderSort(){
        Comparator<Folder> comp=(a,b)->{
            String av=folderVolumeId(a),bv=folderVolumeId(b);
            boolean ap=isPhoneVolume(av),bp=isPhoneVolume(bv);
            if(ap!=bp)return ap?-1:1;
            if(!ap){int byVolume=av.compareToIgnoreCase(bv);if(byVolume!=0)return byVolume;}
            String an=a.displayName==null?"":a.displayName.toLowerCase(Locale.ROOT);
            String bn=b.displayName==null?"":b.displayName.toLowerCase(Locale.ROOT);
            return folderAscending?an.compareTo(bn):bn.compareTo(an);
        };
        Collections.sort(folders,comp);
        rebuildFolderRows();
    }
    private void applyAlbumSort(){
        Comparator<Album> comp=Comparator.comparing(a->a.name==null?"":a.name.toLowerCase(Locale.ROOT));
        if(!albumAscending)comp=comp.reversed();
        Collections.sort(albums,comp);
    }
    private void showMainMenu(View anchor){
        PopupMenu pm=new PopupMenu(this,anchor);
        String[] items={"Carpetas","Buscar","Ordenar","Tamaño de miniaturas","Actualizar","Acerca de"};
        for(int i=0;i<items.length;i++)pm.getMenu().add(0,i,i,items[i]);
        pm.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 0:setFolderMode();return true;case 1:showSearch();return true;case 2:showSort(anchor);return true;case 3:chooseColumns();return true;case 4:loadPhotos();return true;case 5:about();return true;}return false;});
        pm.show();
    }
    private void showOptions(View anchor){
        if(transferRunning||transferAwaitingDelete){Toast.makeText(this,"Espera a que termine la transferencia actual.",Toast.LENGTH_SHORT).show();return;}
        PopupMenu pm=new PopupMenu(this,anchor);
        if(folderMode&&!selectedFolderIds.isEmpty()){
            pm.getMenu().add("Ocultar carpetas seleccionadas ("+selectedFolderIds.size()+")").setOnMenuItemClickListener(i->{beginHideSelectedFolders();return true;});
            pm.getMenu().add("Seleccionar todas las carpetas").setOnMenuItemClickListener(i->{selectedFolderIds.clear();for(Folder folder:folders)selectedFolderIds.add(folder.id);adapter.notifyDataSetChanged();updateStatus();return true;});
            pm.getMenu().add("Cancelar selección").setOnMenuItemClickListener(i->{selectedFolderIds.clear();adapter.notifyDataSetChanged();updateStatus();return true;});
        }else if(!selected.isEmpty()){
            pm.getMenu().add("Mover a…").setOnMenuItemClickListener(i->{pickTransferDestination("move");return true;});
            pm.getMenu().add("Copiar a…").setOnMenuItemClickListener(i->{pickTransferDestination("copy");return true;});
            pm.getMenu().add("Renombrar").setOnMenuItemClickListener(i->{renameSelected();return true;});
            pm.getMenu().add("Compartir").setOnMenuItemClickListener(i->{shareSelected();return true;});
            pm.getMenu().add("Eliminar").setOnMenuItemClickListener(i->{deleteSelected();return true;});
            pm.getMenu().add("Detalles").setOnMenuItemClickListener(i->{showDetails();return true;});
            pm.getMenu().add("Seleccionar todo").setOnMenuItemClickListener(i->{selectAll();return true;});
            pm.getMenu().add("Cancelar selección").setOnMenuItemClickListener(i->{selected.clear();adapter.notifyDataSetChanged();updateStatus();return true;});
        }else{
            if(!folderMode&&!albumMode)pm.getMenu().add("Seleccionar todo").setOnMenuItemClickListener(i->{selectAll();return true;});
            pm.getMenu().add("Ordenar").setOnMenuItemClickListener(i->{showSort(anchor);return true;});
            if(folderMode)pm.getMenu().add("Mostrar carpetas ocultas").setOnMenuItemClickListener(i->{showHiddenFolders();return true;});
            else pm.getMenu().add("Ocultar carpeta…").setOnMenuItemClickListener(i->{chooseFolderToHide();return true;});
            pm.getMenu().add("Actualizar").setOnMenuItemClickListener(i->{loadPhotos();return true;});
        }
        pm.show();
    }
    private void renameSelected(){
        if(selected.size()!=1){Toast.makeText(this,"Selecciona una sola fotografía para renombrar.",Toast.LENGTH_SHORT).show();return;}
        Uri uri=selected.iterator().next();Photo p=findPhoto(uri);if(p==null)return;
        EditText input=new EditText(this);input.setSingleLine(true);input.setText(p.name);input.setTextColor(WHITE);
        new AlertDialog.Builder(this).setTitle("Renombrar").setView(input).setPositiveButton("Guardar",(d,w)->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()||name.equals(".")||name.equals("..")||name.contains("/")){
                Toast.makeText(this,"Escribe un nombre de archivo válido.",Toast.LENGTH_SHORT).show();return;
            }
            pendingRenameUri=uri;pendingRenameName=name;
            if(Build.VERSION.SDK_INT>=30){
                try{
                    startIntentSenderForResult(MediaStore.createWriteRequest(getContentResolver(),java.util.Collections.singletonList(uri)).getIntentSender(),RENAME_REQUEST,null,0,0,0);
                }catch(Exception e){clearPendingRename();Toast.makeText(this,"Android no permitió solicitar permiso para renombrar.",Toast.LENGTH_LONG).show();}
            }else performRename(uri,name);
        }).setNegativeButton("Cancelar",null).show();
    }
    private void performRename(Uri uri,String name){
        try{
            android.content.ContentValues values=new android.content.ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
            int updated=getContentResolver().update(uri,values,null,null);
            if(updated>0){
                selected.clear();clearPendingRename();loadPhotos();
                Toast.makeText(this,"Archivo renombrado.",Toast.LENGTH_SHORT).show();
            }else{
                clearPendingRename();
                Toast.makeText(this,"No se pudo cambiar el nombre del archivo.",Toast.LENGTH_LONG).show();
            }
        }catch(SecurityException securityError){
            if(Build.VERSION.SDK_INT>=29)handleRecoverableRename(securityError);
            else{
                clearPendingRename();
                Toast.makeText(this,"Android no permitió renombrar el archivo.",Toast.LENGTH_LONG).show();
            }
        }catch(Exception error){
            clearPendingRename();
            Toast.makeText(this,"Android no permitió renombrar el archivo.",Toast.LENGTH_LONG).show();
        }
    }
    @android.annotation.TargetApi(29)
    private void handleRecoverableRename(SecurityException securityError){
        if(securityError instanceof android.app.RecoverableSecurityException){
            android.app.RecoverableSecurityException recoverable=(android.app.RecoverableSecurityException)securityError;
            try{
                startIntentSenderForResult(recoverable.getUserAction().getActionIntent().getIntentSender(),RENAME_REQUEST,null,0,0,0);
            }catch(Exception denied){clearPendingRename();Toast.makeText(this,"No se autorizó el cambio de nombre.",Toast.LENGTH_LONG).show();}
        }else{
            clearPendingRename();
            Toast.makeText(this,"Android no permitió renombrar el archivo.",Toast.LENGTH_LONG).show();
        }
    }
    private void clearPendingRename(){pendingRenameUri=null;pendingRenameName=null;}
    private Photo findPhoto(Uri uri){for(Photo p:photos)if(p.uri.equals(uri))return p;return null;}
    private void deleteSelected(){
        if(selected.isEmpty())return;
        ArrayList<Uri> targets=new ArrayList<>(selected);
        new AlertDialog.Builder(this).setTitle("Eliminar fotografías")
            .setMessage("¿Deseas eliminar "+targets.size()+" elemento(s)? Esta acción los enviará a la papelera de Android cuando esté disponible.")
            .setNegativeButton("Cancelar",null).setPositiveButton("Eliminar",(d,w)->{
                try{
                    if(Build.VERSION.SDK_INT>=30){pendingTransferUris.clear();pendingTransferUris.addAll(targets);startIntentSenderForResult(MediaStore.createDeleteRequest(getContentResolver(),targets).getIntentSender(),DELETE_REQUEST,null,0,0,0);}
                    else{for(Uri u:targets)getContentResolver().delete(u,null,null);selected.clear();loadPhotos();}
                }catch(Exception e){Toast.makeText(this,"No se pudo completar la eliminación. Revisa los permisos.",Toast.LENGTH_LONG).show();}
            }).show();
    }
    private static final String TRANSFER_TREE_PREF="transfer_destination_tree";
    private void pickTransferDestination(String mode){
        if(selected.isEmpty())return;
        pendingTransfer=mode;pendingTransferUris.clear();pendingTransferUris.addAll(selected);
        String saved=getSharedPreferences(PREFS,MODE_PRIVATE).getString(TRANSFER_TREE_PREF,null);
        if(saved!=null){try{Uri tree=Uri.parse(saved);showInternalDestination(tree,DocumentsContract.getTreeDocumentId(tree));return;}catch(Exception ignored){}}
        new AlertDialog.Builder(this).setTitle("Permiso inicial para DCIM")
            .setMessage("Para administrar destinos desde Eloria Gallery, selecciona la carpeta DCIM en la siguiente pantalla de Android. Esta autorización se guarda para las próximas operaciones.")
            .setPositiveButton("Continuar",(d,w)->{
                Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(intent,PICK_DESTINATION);
            }).setNegativeButton("Cancelar",(d,w)->clearPendingTransfer()).show();
    }
    private void clearPendingTransfer(){pendingTransferUris.clear();pendingTransfer="";}
    private String documentName(Uri tree,String documentId){
        try(Cursor c=getContentResolver().query(DocumentsContract.buildDocumentUriUsingTree(tree,documentId),
            new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst())return c.getString(0);
        }catch(Exception ignored){}
        return "Carpeta";
    }
    private void showInternalDestination(Uri tree,String parentId){
        final ArrayList<String> ids=new ArrayList<>(), names=new ArrayList<>();
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parentId);
        try(Cursor c=getContentResolver().query(children,
            new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE},
            null,null,DocumentsContract.Document.COLUMN_DISPLAY_NAME+" COLLATE NOCASE ASC")){
            if(c!=null)while(c.moveToNext()){
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))){
                    ids.add(c.getString(0));names.add("📁  "+c.getString(1));
                }
            }
        }catch(Exception e){
            new AlertDialog.Builder(this).setTitle("No se pudo leer la carpeta")
                .setMessage("Comprueba que DCIM sigue disponible y que Eloria Gallery conserva el permiso.")
                .setPositiveButton("Volver a autorizar",(d,w)->{
                    getSharedPreferences(PREFS,MODE_PRIVATE).edit().remove(TRANSFER_TREE_PREF).apply();
                    pickTransferDestination(pendingTransfer);
                }).setNegativeButton("Cancelar",(d,w)->clearPendingTransfer()).show();
            return;
        }
        String currentName=documentName(tree,parentId);
        String[] entries=new String[names.size()+1];
        for(int i=0;i<names.size();i++)entries[i]=names.get(i);
        entries[names.size()]="＋  Nueva carpeta";
        String title="Destino: "+currentName;
        new AlertDialog.Builder(this).setTitle(title)
            .setItems(entries,(dialog,which)->{
                if(which<ids.size())showInternalDestination(tree,ids.get(which));
                else createDestinationFolder(tree,parentId);
            })
            .setNeutralButton("Mover aquí",(d,w)->transferSelected(DocumentsContract.buildDocumentUriUsingTree(tree,parentId)))
            .setPositiveButton("Copiar aquí",(d,w)->{
                pendingTransfer="copy";
                transferSelected(DocumentsContract.buildDocumentUriUsingTree(tree,parentId));
            })
            .setNegativeButton(parentId.equals(DocumentsContract.getTreeDocumentId(tree))?"Cancelar":"Atrás",(d,w)->{
                if(!parentId.equals(DocumentsContract.getTreeDocumentId(tree))){
                    Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,parentId);
                    try{
                        String parentOfParent=DocumentsContract.getDocumentId(parent);
                        int slash=parentOfParent.lastIndexOf('/');
                        if(slash>0)showInternalDestination(tree,parentOfParent.substring(0,slash));
                        else showInternalDestination(tree,DocumentsContract.getTreeDocumentId(tree));
                    }catch(Exception e){showInternalDestination(tree,DocumentsContract.getTreeDocumentId(tree));}
                }else clearPendingTransfer();
            }).show();
    }
    private void createDestinationFolder(Uri tree,String parentId){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("Nombre de la carpeta");input.setTextColor(WHITE);
        new AlertDialog.Builder(this).setTitle("Nueva carpeta").setView(input)
            .setPositiveButton("Crear",(d,w)->{
                String name=input.getText().toString().trim();
                if(name.isEmpty()||name.contains("/")||name.equals(".")||name.equals("..")){Toast.makeText(this,"Escribe un nombre válido.",Toast.LENGTH_SHORT).show();showInternalDestination(tree,parentId);return;}
                try{
                    Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,parentId);
                    Uri created=DocumentsContract.createDocument(getContentResolver(),parent,DocumentsContract.Document.MIME_TYPE_DIR,name);
                    if(created==null)throw new java.io.IOException("No se creó la carpeta");
                    showInternalDestination(tree,DocumentsContract.getDocumentId(created));
                }catch(Exception e){Toast.makeText(this,"No se pudo crear la carpeta en este destino.",Toast.LENGTH_LONG).show();showInternalDestination(tree,parentId);}
            }).setNegativeButton("Cancelar",(d,w)->showInternalDestination(tree,parentId)).show();
    }
    private void transferSelected(Uri parent){
        final ArrayList<Photo> items=new ArrayList<>();
        for(Uri uri:pendingTransferUris){Photo item=findPhoto(uri);if(item!=null)items.add(item);}
        final ArrayList<Uri> sourceUris=new ArrayList<>();
        for(Photo item:items)sourceUris.add(item.uri);
        final int total=items.size();
        final boolean moving="move".equals(pendingTransfer);
        pendingTransferUris.clear();pendingTransfer="";
        if(total==0)return;
        transferRunning=true;grid.setEnabled(false);
        transferProgress.setMax(total);transferProgress.setProgress(0);transferProgress.setVisibility(View.VISIBLE);
        status.setText("Transfiriendo 0 de "+total+" archivo(s)…");
        try{
            transferExecutor.execute(()->{
                int done=0,failed=0,deleted=0;
                for(Photo item:items){
                    Uri dest=null;
                    try{
                        String mime=getContentResolver().getType(item.uri);
                        if(mime==null||mime.isEmpty())mime=item.video?"video/mp4":"image/jpeg";
                        String name=item.name==null?"archivo":item.name;
                        dest=DocumentsContract.createDocument(getContentResolver(),parent,mime,name);
                        if(dest==null)throw new java.io.IOException("No se pudo crear el archivo de destino");
                        try(java.io.InputStream in=getContentResolver().openInputStream(item.uri);
                            java.io.OutputStream out=getContentResolver().openOutputStream(dest)){
                            if(in==null||out==null)throw new java.io.IOException("No se pudo abrir el archivo");
                            byte[] buffer=new byte[65536];int n;
                            while((n=in.read(buffer))>0)out.write(buffer,0,n);
                            out.flush();
                        }
                        done++;
                    }catch(Exception copyError){
                        failed++;
                        if(dest!=null)try{DocumentsContract.deleteDocument(getContentResolver(),dest);}catch(Exception ignored){}
                        android.util.Log.e("GaleriaPropia","Error al transferir "+item.uri,copyError);
                    }
                    final int progressDone=done+failed,progressTotal=total;
                    main.post(()->{if(transferProgress!=null){transferProgress.setMax(progressTotal);transferProgress.setProgress(progressDone);}status.setText("Transfiriendo "+progressDone+" de "+progressTotal+" archivo(s)…");});
                }
                if(moving&&done==total&&Build.VERSION.SDK_INT<30){
                    for(Uri uri:sourceUris){
                        try{if(getContentResolver().delete(uri,null,null)>0)deleted++;}
                        catch(Exception deleteError){android.util.Log.w("GaleriaPropia","No se pudo borrar el original "+uri,deleteError);}
                    }
                }
                final int completed=done,failedCount=failed,deletedCount=deleted;
                main.post(()->{
                    if(isFinishing()||isDestroyed())return;
                    transferRunning=false;
                    if(moving&&completed==total&&total>0&&Build.VERSION.SDK_INT>=30){
                        transferAwaitingDelete=true;
                        status.setText("Esperando confirmación para eliminar los originales...");
                        try{
                            startIntentSenderForResult(MediaStore.createDeleteRequest(getContentResolver(),sourceUris).getIntentSender(),DELETE_REQUEST,null,0,0,0);
                        }catch(Exception deleteError){
                            transferAwaitingDelete=false;grid.setEnabled(true);
                            Toast.makeText(this,"Las copias se completaron, pero los originales se conservaron porque Android no autorizó eliminarlos.",Toast.LENGTH_LONG).show();
                        }
                    }else{
                        grid.setEnabled(true);transferProgress.setVisibility(View.GONE);
                        if(moving&&completed==total&&total>0&&deletedCount==total){
                            selected.clear();loadPhotos();
                            Toast.makeText(this,"Movimiento completado.",Toast.LENGTH_LONG).show();
                        }else if(!moving&&failedCount==0){
                            selected.clear();adapter.notifyDataSetChanged();updateStatus();
                            Toast.makeText(this,completed+" archivo(s) copiados.",Toast.LENGTH_LONG).show();
                        }else{
                            Toast.makeText(this,completed+" de "+total+" archivo(s) copiados. Los originales se conservaron cuando no se pudo completar el movimiento; revisa el destino.",Toast.LENGTH_LONG).show();
                            updateStatus();
                        }
                    }
                });
            });
        }catch(RejectedExecutionException rejected){
            transferRunning=false;grid.setEnabled(true);transferProgress.setVisibility(View.GONE);
            Toast.makeText(this,"No se pudo iniciar la transferencia. Inténtalo de nuevo.",Toast.LENGTH_LONG).show();
        }
    }
    private void showSort(View anchor){
        if(folderMode){
            String[] options={"Nombre (A–Z)","Nombre (Z–A)"};
            new AlertDialog.Builder(this).setTitle("Ordenar carpetas").setItems(options,(d,w)->{
                folderAscending=(w==0);applyFolderSort();adapter.notifyDataSetChanged();
            }).show();
            return;
        }
        if(albumMode){
            String[] options={"Nombre (A–Z)","Nombre (Z–A)"};
            new AlertDialog.Builder(this).setTitle("Ordenar álbumes").setItems(options,(d,w)->{
                albumAscending=(w==0);applyAlbumSort();adapter.notifyDataSetChanged();
            }).show();
            return;
        }
        String[] options={"Nombre (A–Z)","Nombre (Z–A)","Fecha (más recientes primero)","Fecha (más antiguas primero)","Tamaño (mayor primero)","Tamaño (menor primero)"};
        new AlertDialog.Builder(this).setTitle("Ordenar fotografías").setItems(options,(d,w)->{
            if(w<2){sort="name";ascending=(w==0);}
            else if(w<4){sort="date";ascending=(w==3);}
            else{sort="size";ascending=(w==5);}
            applySort();adapter.notifyDataSetChanged();
        }).show();
    }
    private void chooseColumns(){
        if(folderMode){
            Toast.makeText(this,"Las carpetas mantienen una cuadrícula fija de 2 columnas.",Toast.LENGTH_SHORT).show();
            return;
        }
        String[] opts={"2 columnas","3 columnas","4 columnas","5 columnas","6 columnas","7 columnas"};
        new AlertDialog.Builder(this).setTitle("Tamaño de miniaturas").setSingleChoiceItems(opts,columns-2,(d,w)->{columns=w+2;((GridLayoutManager)grid.getLayoutManager()).setSpanCount(columns);adapter.notifyDataSetChanged();d.dismiss();}).setNegativeButton("Cancelar",null).show();
    }
    private void showSearch(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("Ej.: nombre:foto carpeta:viaje fecha:2026-12-01");input.setInputType(InputType.TYPE_CLASS_TEXT);input.setTextColor(WHITE);input.setHintTextColor(MUTED);input.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        new AlertDialog.Builder(this).setTitle("Buscar").setView(input)
            .setPositiveButton("Buscar",(d,w)->{
                history.clear();filter=input.getText().toString().trim().toLowerCase(Locale.ROOT);
                folderMode=false;albumMode=false;activeAlbumId=null;activeFolderId=null;
                ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(columns);
                applySort();updateHeader();adapter.notifyDataSetChanged();
            })
            .setNeutralButton("Limpiar",(d,w)->{
                history.clear();filter="";folderMode=false;albumMode=false;activeAlbumId=null;activeFolderId=null;
                ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(columns);
                rebuildVisiblePhotos();updateHeader();adapter.notifyDataSetChanged();
            }).setNegativeButton("Cancelar",null).show();
    }
    private void chooseFolderToHide(){
        if(activeFolderId==null){Toast.makeText(this,"Abre la carpeta que deseas ocultar y vuelve a intentarlo.",Toast.LENGTH_LONG).show();return;}
        pendingHideFolderIds.clear();pendingHideFolderIds.add(activeFolderId);pendingHideIndex=0;
        ensureDcimPermissionAndHide();
    }
    private void beginHideSelectedFolders(){
        pendingHideFolderIds.clear();pendingHideFolderIds.addAll(selectedFolderIds);pendingHideIndex=0;
        if(pendingHideFolderIds.isEmpty())return;
        selectedFolderIds.clear();adapter.notifyDataSetChanged();ensureDcimPermissionAndHide();
    }
    private void ensureDcimPermissionAndHide(){
        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        String saved=prefs.getString("dcim_tree","");
        if(saved!=null&&!saved.isEmpty()){
            try{Uri tree=Uri.parse(saved);DocumentsContract.getTreeDocumentId(tree);hidePendingDcimFolders(tree);return;}
            catch(Exception ignored){prefs.edit().remove("dcim_tree").apply();}
        }
        new AlertDialog.Builder(this).setTitle("Autorizar DCIM una sola vez")
            .setMessage("Selecciona la carpeta DCIM. Eloria guardará este permiso y después podrás ocultar cualquier subcarpeta seleccionada sin volver a abrir el selector.")
            .setPositiveButton("Seleccionar DCIM",(d,w)->{
                Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(intent,HIDE_FOLDER_REQUEST);
            }).setNegativeButton("Cancelar",(d,w)->{pendingHideFolderIds.clear();pendingHideIndex=0;}).show();
    }
    private void hidePendingDcimFolders(Uri tree){
        int hiddenCount=0, skipped=0;
        for(String folderId:new ArrayList<>(pendingHideFolderIds)){
            String prefix="external_primary::";
            if(!folderId.startsWith(prefix)){skipped++;continue;}
            String relative=folderId.substring(prefix.length());
            while(relative.startsWith("/"))relative=relative.substring(1);
            while(relative.endsWith("/"))relative=relative.substring(0,relative.length()-1);
            if(!relative.startsWith("DCIM/")||relative.equals("DCIM")){skipped++;continue;}
            String documentId="primary:"+relative;
            try{
                Uri folderUri=DocumentsContract.buildDocumentUriUsingTree(tree,documentId);
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,documentId);
                boolean exists=false;
                try(Cursor cur=getContentResolver().query(children,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                    if(cur!=null)while(cur.moveToNext())if(".nomedia".equals(cur.getString(0)))exists=true;
                }
                boolean created=false;
                if(!exists){
                    Uri marker=DocumentsContract.createDocument(getContentResolver(),folderUri,"application/octet-stream",".nomedia");
                    if(marker==null)throw new java.io.IOException("No se pudo crear .nomedia");
                    created=true;
                }
                String hiddenPath=prefix+relative+"/";
                SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
                HashSet<String> paths=new HashSet<>(prefs.getStringSet("dcim_hidden_paths",new HashSet<>()));
                HashSet<String> owned=new HashSet<>(prefs.getStringSet("dcim_owned_nomedia_paths",new HashSet<>()));
                paths.add(hiddenPath);if(created)owned.add(hiddenPath);
                prefs.edit().putStringSet("dcim_hidden_paths",paths).putStringSet("dcim_owned_nomedia_paths",owned).apply();
                hiddenCount++;
            }catch(Exception e){android.util.Log.e("Eloria","No se pudo ocultar "+folderId,e);skipped++;}
        }
        pendingHideFolderIds.clear();pendingHideIndex=0;
        loadPhotos();
        String message=hiddenCount+" carpeta(s) ocultada(s)."+(skipped>0?" "+skipped+" no se pudieron ocultar; solo se admiten subcarpetas de DCIM del almacenamiento interno.":"");
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==PICK_DESTINATION){
            if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null){
                Uri tree=data.getData();
                try{
                    getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    getSharedPreferences(PREFS,MODE_PRIVATE).edit().putString(TRANSFER_TREE_PREF,tree.toString()).apply();
                    showInternalDestination(tree,DocumentsContract.getTreeDocumentId(tree));
                }catch(Exception e){Toast.makeText(this,"No se pudo guardar el permiso de DCIM.",Toast.LENGTH_LONG).show();clearPendingTransfer();}
            }else clearPendingTransfer();
            return;
        }
        if(requestCode==RENAME_REQUEST){
            Uri uri=pendingRenameUri;String name=pendingRenameName;
            if(resultCode==RESULT_OK&&uri!=null&&name!=null)performRename(uri,name);
            else clearPendingRename();
            return;
        }
        if(requestCode==DELETE_REQUEST){
            boolean wasTransfer=transferAwaitingDelete;
            transferAwaitingDelete=false;pendingTransferUris.clear();grid.setEnabled(true);transferProgress.setVisibility(View.GONE);
            if(resultCode==RESULT_OK){selected.clear();loadPhotos();Toast.makeText(this,"Elementos eliminados.",Toast.LENGTH_SHORT).show();}
            else if(wasTransfer)Toast.makeText(this,"Los originales se conservaron; las copias siguen en el destino.",Toast.LENGTH_LONG).show();
            updateStatus();
            return;
        }
        if(requestCode==HIDE_FOLDER_REQUEST){
            if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null){
                Uri chosenTree=data.getData();
                String documentId=DocumentsContract.getTreeDocumentId(chosenTree);
                if(!"primary:DCIM".equalsIgnoreCase(documentId)&&!"primary:DCIM/".equalsIgnoreCase(documentId)){
                    Toast.makeText(this,"Debes seleccionar la carpeta DCIM, no una subcarpeta.",Toast.LENGTH_LONG).show();
                    pendingHideFolderIds.clear();pendingHideIndex=0;return;
                }
                try{
                    getContentResolver().takePersistableUriPermission(chosenTree,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    getSharedPreferences(PREFS,MODE_PRIVATE).edit().putString("dcim_tree",chosenTree.toString()).apply();
                    hidePendingDcimFolders(chosenTree);
                }catch(Exception e){
                    android.util.Log.e("Eloria","No se pudo guardar el permiso de DCIM",e);
                    Toast.makeText(this,"No se pudo guardar el permiso de DCIM.",Toast.LENGTH_LONG).show();
                    pendingHideFolderIds.clear();pendingHideIndex=0;
                }
            }else{
                pendingHideFolderIds.clear();pendingHideIndex=0;
                Toast.makeText(this,"Se canceló la autorización de DCIM.",Toast.LENGTH_SHORT).show();
            }
            return;
        }
    }
    private void showHiddenFolders(){
        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        HashSet<String> hidden=new HashSet<>(prefs.getStringSet("uris",new HashSet<>()));
        HashSet<String> dcimHidden=new HashSet<>(prefs.getStringSet("dcim_hidden_paths",new HashSet<>()));
        ArrayList<String> values=new ArrayList<>(hidden);
        for(String path:dcimHidden)values.add("DCIMPATH|"+path);
        if(values.isEmpty()){new AlertDialog.Builder(this).setTitle("Carpetas ocultas").setMessage("No hay carpetas ocultas registradas.").setPositiveButton("Cerrar",null).show();return;}
        ArrayList<String> labels=new ArrayList<>();
        for(String value:values){
            String label="Carpeta";
            if(value.startsWith("DCIMPATH|")){
                String path=value.substring("DCIMPATH|".length());
                int slash=path.lastIndexOf('/',path.length()-2);
                label=slash>=0?path.substring(slash+1,path.length()-1):path;
                labels.add(label);continue;
            }
            try{
                Uri tree=Uri.parse(value);
                String id=DocumentsContract.getTreeDocumentId(tree);
                int slash=id.lastIndexOf('/');
                label=slash>=0?id.substring(slash+1):id;
                if(label.contains(":"))label=label.substring(label.indexOf(':')+1);
                if(label.isEmpty())label="Carpeta";
            }catch(Exception ignored){}
            labels.add(label);
        }
        ArrayList<Integer> order=new ArrayList<>();
        for(int i=0;i<values.size();i++)order.add(i);
        order.sort((a,b)->labels.get(a).compareToIgnoreCase(labels.get(b)));
        String[] entries=new String[order.size()],targets=new String[order.size()];
        for(int i=0;i<order.size();i++){entries[i]=labels.get(order.get(i));targets[i]=values.get(order.get(i));}
        boolean[] checked=new boolean[entries.length];
        new AlertDialog.Builder(this).setTitle("Mostrar carpetas ocultas")
            .setMultiChoiceItems(entries,checked,(dialog,which,isChecked)->checked[which]=isChecked)
            .setPositiveButton("Restaurar seleccionadas",(dialog,which)->{
                int restored=0;
                for(int i=0;i<targets.length;i++)if(checked[i]){restoreHiddenFolder(targets[i]);restored++;}
                if(restored==0)Toast.makeText(this,"No seleccionaste carpetas.",Toast.LENGTH_SHORT).show();
            }).setNegativeButton("Cerrar",null).show();
    }
    private void restoreHiddenFolder(String value){
        if(value.startsWith("DCIMPATH|")){
            String path=value.substring("DCIMPATH|".length());
            try{
                SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
                Uri tree=Uri.parse(prefs.getString("dcim_tree",""));
                String relative=path.substring("external_primary::".length());
                while(relative.endsWith("/"))relative=relative.substring(0,relative.length()-1);
                String documentId="primary:"+relative;
                Uri folderUri=DocumentsContract.buildDocumentUriUsingTree(tree,documentId);
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,documentId);
                Uri marker=null;
                try(Cursor cur=getContentResolver().query(children,new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                    if(cur!=null)while(cur.moveToNext())if(".nomedia".equals(cur.getString(1))){marker=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(0));break;}
                }
                HashSet<String> owned=new HashSet<>(prefs.getStringSet("dcim_owned_nomedia_paths",new HashSet<>()));
                if(marker!=null&&owned.contains(path))DocumentsContract.deleteDocument(getContentResolver(),marker);
                HashSet<String> paths=new HashSet<>(prefs.getStringSet("dcim_hidden_paths",new HashSet<>()));
                paths.remove(path);owned.remove(path);
                prefs.edit().putStringSet("dcim_hidden_paths",paths).putStringSet("dcim_owned_nomedia_paths",owned).apply();
                Toast.makeText(this,"Carpeta restaurada.",Toast.LENGTH_LONG).show();loadPhotos();
            }catch(Exception e){android.util.Log.e("Eloria","No se pudo restaurar "+path,e);Toast.makeText(this,"No se pudo restaurar la carpeta. Revisa el permiso DCIM.",Toast.LENGTH_LONG).show();}
            return;
        }
        try{
            Uri tree=Uri.parse(value);
            Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            Uri marker=null;
            try(Cursor cur=getContentResolver().query(children,new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                if(cur!=null)while(cur.moveToNext())if(".nomedia".equals(cur.getString(1))){marker=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(0));break;}
            }
            SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
            HashSet<String> owned=new HashSet<>(prefs.getStringSet("owned_nomedia",new HashSet<>()));
            if(marker!=null&&owned.contains(value))DocumentsContract.deleteDocument(getContentResolver(),marker);
            HashSet<String> hidden=new HashSet<>(prefs.getStringSet("uris",new HashSet<>()));
            hidden.remove(value);owned.remove(value);
            prefs.edit().putStringSet("uris",hidden).putStringSet("owned_nomedia",owned).apply();
            Toast.makeText(this,"Carpeta restaurada. Android volverá a indexar sus fotografías.",Toast.LENGTH_LONG).show();loadPhotos();
        }catch(Exception e){Toast.makeText(this,"No se pudo restaurar la carpeta. Revisa los permisos.",Toast.LENGTH_LONG).show();}
    }
    private void about(){new AlertDialog.Builder(this).setTitle("ELORIA GALLERY").setMessage("ELORIA GALLERY · Tu espacio personal para fotos y recuerdos.\nInterfaz negro puro con identidad multicolor.").setPositiveButton("Cerrar",null).show();}
    private void selectAll(){selected.clear();for(Photo p:visiblePhotos)selected.add(p.uri);adapter.notifyDataSetChanged();updateStatus();}
    private class SelectionDragListener implements RecyclerView.OnItemTouchListener{
        private final android.view.GestureDetector detector=new android.view.GestureDetector(MainActivity.this,new android.view.GestureDetector.SimpleOnGestureListener(){
            @Override public void onLongPress(android.view.MotionEvent e){android.view.View child=grid.findChildViewUnder(e.getX(),e.getY());if(child==null||folderMode||albumMode)return;int pos=grid.getChildAdapterPosition(child);if(pos<0||pos>=visiblePhotos.size())return;dragSelecting=true;selected.add(visiblePhotos.get(pos).uri);adapter.notifyDataSetChanged();updateStatus();}
        });
        private boolean dragSelecting=false;private int lastPosition=-1;
        @Override public boolean onInterceptTouchEvent(RecyclerView rv,MotionEvent e){detector.onTouchEvent(e);if(dragSelecting&&e.getActionMasked()==MotionEvent.ACTION_MOVE)return true;if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){dragSelecting=false;lastPosition=-1;}return false;}
        @Override public void onTouchEvent(RecyclerView rv,MotionEvent e){if(!dragSelecting)return;if(e.getActionMasked()==MotionEvent.ACTION_MOVE){float y=e.getY();if(y<80)rv.scrollBy(0,-24);else if(y>rv.getHeight()-80)rv.scrollBy(0,24);android.view.View child=rv.findChildViewUnder(e.getX(),e.getY());if(child!=null){int pos=rv.getChildAdapterPosition(child);if(pos>=0&&pos<visiblePhotos.size()&&pos!=lastPosition){selected.add(visiblePhotos.get(pos).uri);lastPosition=pos;adapter.notifyDataSetChanged();updateStatus();}}}else if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){dragSelecting=false;lastPosition=-1;}}
        @Override public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept){}
    }
    private boolean matches(Photo p){
        if(filter==null||filter.trim().isEmpty())return true;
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
                }else if("fecha".equals(key)||"date".equals(key)){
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
        String details="Nombre: "+p.name+"\nÁlbum: "+p.folder+"\nFecha: "+DateFormat.getDateTimeInstance().format(new Date(p.date*1000))+"\nTamaño: "+android.text.format.Formatter.formatShortFileSize(this,p.size);
        new AlertDialog.Builder(this).setTitle("Detalles de fotografía").setMessage(details).setPositiveButton("Cerrar",null).show();
    }
    private void shareSelected(){
        if(selected.isEmpty()){Toast.makeText(this,"Mantén pulsada una fotografía para seleccionarla.",Toast.LENGTH_SHORT).show();return;}
        Intent i=new Intent(Intent.ACTION_SEND_MULTIPLE);i.setType("image/*");i.putParcelableArrayListExtra(Intent.EXTRA_STREAM,new ArrayList<>(selected));i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(Intent.createChooser(i,"Compartir fotografías"));
    }
    /*
     * RecyclerView adapter: each bound holder is refreshed from the current
     * model item. Click handlers are replaced on every bind, so recycled
     * holders cannot retain a previous folder/photo reference.
     */
    private class PhotoAdapter extends RecyclerView.Adapter<PhotoAdapter.PhotoHolder>{
        private static final int TYPE_FOLDER=1, TYPE_ALBUM=2, TYPE_PHOTO=3;

        class PhotoHolder extends RecyclerView.ViewHolder{
            final FrameLayout cell;
            final ImageView image;
            final GridLayout previewGrid;
            final ImageView[] previewImages;
            final TextView label,videoMark,selectionMark;
            PhotoHolder(FrameLayout root,ImageView photo,GridLayout previews,ImageView[] previewItems,TextView caption,TextView mark,TextView selection){
                super(root);cell=root;image=photo;previewGrid=previews;previewImages=previewItems;label=caption;videoMark=mark;selectionMark=selection;
            }
        }

        private static final int TYPE_SECTION=4;
        @Override public int getItemCount(){
            return folderMode?folderRows.size():(albumMode?albums.size():visiblePhotos.size());
        }

        @Override public int getItemViewType(int position){
            if(folderMode&&folderRows.get(position) instanceof String)return TYPE_SECTION;
            return folderMode?TYPE_FOLDER:(albumMode?TYPE_ALBUM:TYPE_PHOTO);
        }

        @Override public PhotoHolder onCreateViewHolder(ViewGroup parent,int viewType){
            FrameLayout cell=new FrameLayout(MainActivity.this);
            cell.setClickable(true);
            cell.setFocusable(true);
            ImageView image=new ImageView(MainActivity.this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setClickable(false);
            image.setFocusable(false);
            cell.addView(image,new FrameLayout.LayoutParams(-1,-1));
            GridLayout previews=new GridLayout(MainActivity.this);
            previews.setColumnCount(2);previews.setRowCount(2);
            previews.setVisibility(View.GONE);
            ImageView[] previewItems=new ImageView[4];
            for(int i=0;i<4;i++){
                ImageView thumb=new ImageView(MainActivity.this);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                GridLayout.LayoutParams thumbLp=new GridLayout.LayoutParams();
                thumbLp.width=0;thumbLp.height=0;
                thumbLp.columnSpec=GridLayout.spec(i%2,1,1f);
                thumbLp.rowSpec=GridLayout.spec(i/2,1,1f);
                thumbLp.setMargins(1,1,1,1);
                previews.addView(thumb,thumbLp);previewItems[i]=thumb;
            }
            cell.addView(previews,new FrameLayout.LayoutParams(-1,-1));
            TextView label=text("",13,WHITE);
            label.setGravity(Gravity.BOTTOM);
            label.setPadding(8,24,6,7);
            label.setBackgroundColor(0x88000000);
            label.setClickable(false);
            label.setFocusable(false);
            cell.addView(label,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            TextView videoMark=text("▶",18,WHITE);videoMark.setGravity(Gravity.CENTER);videoMark.setBackgroundColor(0xaa000000);
            cell.addView(videoMark,new FrameLayout.LayoutParams(40,40,Gravity.CENTER));
            TextView selection=text("✓",20,BLACK);selection.setGravity(Gravity.CENTER);selection.setTypeface(null,android.graphics.Typeface.BOLD);selection.setBackground(new android.graphics.drawable.GradientDrawable());
            android.graphics.drawable.GradientDrawable checkBg=(android.graphics.drawable.GradientDrawable)selection.getBackground();checkBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);checkBg.setColor(WHITE);checkBg.setStroke(2,0xff777777);selection.setVisibility(View.GONE);
            FrameLayout.LayoutParams checkLp=new FrameLayout.LayoutParams(34,34,Gravity.TOP|Gravity.RIGHT);checkLp.setMargins(0,6,6,0);cell.addView(selection,checkLp);
            int width=Math.max(1,getResources().getDisplayMetrics().widthPixels/(folderMode?2:columns));
            RecyclerView.LayoutParams lp=new RecyclerView.LayoutParams(-1,width);
            lp.setMargins(1,1,1,1);
            cell.setLayoutParams(lp);
            return new PhotoHolder(cell,image,previews,previewItems,label,videoMark,selection);
        }

        @Override public void onBindViewHolder(PhotoHolder holder,int position){
            if(folderMode&&folderRows.get(position) instanceof String){
                ViewGroup.LayoutParams headerLp=holder.cell.getLayoutParams();
                if(headerLp!=null){headerLp.height=(int)(42*getResources().getDisplayMetrics().density);holder.cell.setLayoutParams(headerLp);}
                holder.cell.setBackgroundColor(0xff171717);holder.image.setVisibility(View.GONE);holder.previewGrid.setVisibility(View.GONE);
                holder.videoMark.setVisibility(View.GONE);holder.selectionMark.setVisibility(View.GONE);
                holder.label.setVisibility(View.VISIBLE);holder.label.setGravity(Gravity.CENTER_VERTICAL);holder.label.setText("  "+folderRows.get(position));
                holder.label.setTextSize(12);holder.label.setTextColor(0xffcccccc);holder.label.setPadding(12,0,8,0);holder.label.setBackgroundColor(0xff171717);
                holder.cell.setOnClickListener(null);holder.cell.setOnLongClickListener(null);holder.cell.setContentDescription((String)folderRows.get(position));
                return;
            }
            int targetHeight=Math.max(1,getResources().getDisplayMetrics().widthPixels/(folderMode?2:columns));
            ViewGroup.LayoutParams current=holder.cell.getLayoutParams();
            if(current instanceof RecyclerView.LayoutParams&&current.height!=targetHeight){
                current.height=targetHeight;holder.cell.setLayoutParams(current);
            }
            if(folderMode){
                Folder folder=(Folder)folderRows.get(position);
                holder.videoMark.setVisibility(View.GONE);
                holder.selectionMark.setVisibility(selectedFolderIds.contains(folder.id)?View.VISIBLE:View.GONE);
                holder.label.setVisibility(View.VISIBLE);
                holder.label.setText(folder.displayName);
                holder.label.setMaxLines(1);
                holder.cell.setBackgroundColor(BLACK);
                holder.image.setVisibility(View.GONE);
                holder.previewGrid.setVisibility(View.VISIBLE);
                for(int i=0;i<4;i++){
                    if(i<folder.previews.size()){
                        holder.previewImages[i].setVisibility(View.VISIBLE);
                        loadThumb(folder.previews.get(i),holder.previewImages[i]);
                    }else{
                        holder.previewImages[i].setVisibility(View.INVISIBLE);
                        holder.previewImages[i].setImageDrawable(null);
                    }
                }
                holder.cell.setOnLongClickListener(v->{
                    if(selectedFolderIds.contains(folder.id))selectedFolderIds.remove(folder.id);else selectedFolderIds.add(folder.id);
                    notifyDataSetChanged();updateStatus();return true;
                });
                holder.cell.setOnClickListener(v->{
                    if(!selectedFolderIds.isEmpty()){
                        if(selectedFolderIds.contains(folder.id))selectedFolderIds.remove(folder.id);else selectedFolderIds.add(folder.id);
                        notifyDataSetChanged();updateStatus();
                    }else openFolder(folder);
                });
                holder.cell.setContentDescription((selectedFolderIds.contains(folder.id)?"Seleccionada. ":"")+"Carpeta "+folder.displayName+". Mantén pulsada para seleccionar.");
            }else if(albumMode){
                Album album=albums.get(position);
                holder.videoMark.setVisibility(View.GONE);
                holder.selectionMark.setVisibility(View.GONE);
                holder.previewGrid.setVisibility(View.GONE);
                holder.image.setVisibility(View.VISIBLE);
                holder.label.setVisibility(View.VISIBLE);
                holder.label.setText(album.name+" · "+album.count);
                holder.cell.setBackgroundColor(BLACK);
                loadThumb(album.cover,holder.image);
                holder.cell.setOnLongClickListener(null);
                holder.cell.setOnClickListener(v->{
                    android.util.Log.d("GaleriaPropia","Open album "+album.id);
                    openAlbum(album);
                });
                holder.cell.setContentDescription("Abrir álbum "+album.name);
            }else{
                Photo photo=visiblePhotos.get(position);
                Uri uri=photo.uri;
                holder.previewGrid.setVisibility(View.GONE);
                holder.image.setVisibility(View.VISIBLE);
                holder.label.setVisibility(View.GONE);
                holder.videoMark.setVisibility(photo.video?View.VISIBLE:View.GONE);
                holder.cell.setBackgroundColor(BLACK);
                loadThumb(uri,holder.image);
                holder.selectionMark.setVisibility(selected.contains(uri)?View.VISIBLE:View.GONE);
                holder.cell.setOnLongClickListener(null);
                holder.cell.setOnClickListener(v->{
                    android.util.Log.d("GaleriaPropia","Open photo "+uri);
                    if(!selected.isEmpty()){
                        if(selected.contains(uri))selected.remove(uri);else selected.add(uri);
                        updateStatus();
                        notifyDataSetChanged();
                    }else if(photo.video){
                        Intent videoIntent=new Intent(Intent.ACTION_VIEW);
                        videoIntent.setDataAndType(uri,"video/*");
                        videoIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try{startActivity(Intent.createChooser(videoIntent,"Abrir video con"));}
                        catch(Exception error){Toast.makeText(MainActivity.this,"No hay un reproductor externo disponible.",Toast.LENGTH_SHORT).show();}
                    }else{
                        ArrayList<String> viewerItems=new ArrayList<>();int start=0;
                        for(Photo item:visiblePhotos){if(!item.video){if(item.uri.equals(uri))start=viewerItems.size();viewerItems.add(item.uri.toString());}}
                        ViewerActivity.setPhotoItems(viewerItems);
                        Intent intent=new Intent(MainActivity.this,ViewerActivity.class);
                        intent.setData(uri);intent.putExtra("photo_path",photo.path);intent.putExtra("photo_index",start);
                        try{startActivity(intent);}catch(Exception error){
                            android.util.Log.e("GaleriaPropia","No se pudo iniciar el visor para "+uri,error);
                            Toast.makeText(MainActivity.this,"No se pudo abrir el visor. Intenta nuevamente.",Toast.LENGTH_SHORT).show();
                        }
                    }
                });
                holder.cell.setContentDescription("Abrir fotografía "+(photo.name==null?"":photo.name));
            }
        }
    }
    private void loadThumb(Uri uri,ImageView target){
        Photo item=findPhoto(uri);
        loadThumb(uri,target,item==null?null:item.path,item!=null&&item.video);
    }
    private void loadThumb(Uri uri,ImageView target,String filePath,boolean videoHint){
        String key=uri.toString();
        target.setTag(key);
        Bitmap cached=cache.get(key);
        if(cached!=null){target.setImageBitmap(cached);return;}
        target.setImageDrawable(null);
        java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<ImageView>> targets=
            thumbnailTargets.computeIfAbsent(key,k->new java.util.concurrent.CopyOnWriteArrayList<>());
        targets.add(new java.lang.ref.WeakReference<>(target));
        if(!pendingThumbs.add(key))return;
        try{
            thumbnailExecutor.execute(()->{
                Bitmap bitmap=null;
                boolean isVideo=videoHint;
                try{
                    String mime=getContentResolver().getType(uri);
                    isVideo=isVideo||(mime!=null&&mime.startsWith("video/"));
                }catch(Exception ignored){}
                if(!isVideo&&filePath!=null){
                    String lower=filePath.toLowerCase(Locale.ROOT);
                    isVideo=lower.endsWith(".mp4")||lower.endsWith(".mkv")||lower.endsWith(".mov")||lower.endsWith(".3gp")||lower.endsWith(".avi")||lower.endsWith(".webm")||lower.endsWith(".m4v");
                }
                if(isVideo){
                    // Solicitar primero la miniatura al proveedor MediaStore en Android 10+.
                    // Es el camino nativo y evita decodificar el video completo cuando está disponible.
                    if(Build.VERSION.SDK_INT>=29){
                        try{bitmap=getContentResolver().loadThumbnail(uri,new android.util.Size(384,384),null);}
                        catch(Exception providerError){android.util.Log.d("GaleriaPropia","MediaStore no entregó miniatura de video; se probará extracción alternativa",providerError);}
                    }

                    // First try the real filesystem path. On some Xiaomi/MIUI
                    // MediaStore URI frame extraction returns null while path decoding works.
                    if(filePath!=null&&!filePath.isEmpty()){
                        try{
                            if(Build.VERSION.SDK_INT>=29){
                                bitmap=android.media.ThumbnailUtils.createVideoThumbnail(
                                    new java.io.File(filePath),new android.util.Size(384,384),null);
                            }else{
                                bitmap=android.media.ThumbnailUtils.createVideoThumbnail(
                                    filePath,android.provider.MediaStore.Video.Thumbnails.MINI_KIND);
                            }
                        }catch(Exception pathError){
                            android.util.Log.w("GaleriaPropia","No se pudo generar portada desde ruta "+filePath,pathError);
                        }
                    }
                    if(bitmap==null){
                        android.media.MediaMetadataRetriever retriever=null;
                        try{
                            retriever=new android.media.MediaMetadataRetriever();
                            retriever.setDataSource(MainActivity.this,uri);
                            bitmap=retriever.getFrameAtTime(1000000L,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                            if(bitmap==null)bitmap=retriever.getFrameAtTime(-1L,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                            if(bitmap==null)bitmap=retriever.getFrameAtTime(0L,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                        }catch(Exception videoError){
                            android.util.Log.w("GaleriaPropia","No se pudo extraer fotograma del video "+uri,videoError);
                        }finally{if(retriever!=null)try{retriever.release();}catch(Exception ignored){}}
                    }
                    // Some MIUI/Android 15 providers reject URI-based extraction.
                    // Retry through an explicitly opened file descriptor.
                    if(bitmap==null){
                        android.media.MediaMetadataRetriever fdRetriever=null;
                        try(android.os.ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(uri,"r")){
                            if(pfd!=null){
                                fdRetriever=new android.media.MediaMetadataRetriever();
                                fdRetriever.setDataSource(pfd.getFileDescriptor());
                                bitmap=fdRetriever.getFrameAtTime(-1L,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                                if(bitmap==null)bitmap=fdRetriever.getFrameAtTime(0L,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                            }
                        }catch(Exception fdError){
                            android.util.Log.w("GaleriaPropia","No se pudo extraer fotograma mediante descriptor "+uri,fdError);
                        }finally{if(fdRetriever!=null)try{fdRetriever.release();}catch(Exception ignored){}}
                    }
                    if(bitmap==null){
                        try{
                            long id=ContentUris.parseId(uri);
                            bitmap=MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(),id,MediaStore.Video.Thumbnails.MINI_KIND,null);
                        }catch(Exception legacyError){android.util.Log.d("GaleriaPropia","MediaStore no entregó portada "+uri,legacyError);}
                    }
                }
                if(bitmap==null){
                    try{
                        if(Build.VERSION.SDK_INT>=29)bitmap=getContentResolver().loadThumbnail(uri,new android.util.Size(384,384),null);
                        else{
                            android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();o.inSampleSize=4;
                            try(java.io.InputStream in=getContentResolver().openInputStream(uri)){if(in!=null)bitmap=android.graphics.BitmapFactory.decodeStream(in,null,o);}
                        }
                    }catch(Exception first){android.util.Log.d("GaleriaPropia","No se pudo cargar miniatura "+uri,first);}
                }
                if(bitmap!=null){
                    int max=isVideo?384:512;int longest=Math.max(bitmap.getWidth(),bitmap.getHeight());
                    if(longest>max){
                        float scale=(float)max/(float)longest;
                        Bitmap scaled=Bitmap.createScaledBitmap(bitmap,Math.max(1,Math.round(bitmap.getWidth()*scale)),Math.max(1,Math.round(bitmap.getHeight()*scale)),true);
                        if(scaled!=bitmap)bitmap.recycle();bitmap=scaled;
                    }
                }
                Bitmap result=bitmap;
                final boolean videoResult=isVideo;
                main.post(()->{
                    if(result!=null&&!isFinishing()&&!isDestroyed()){
                        cache.put(key,result);
                        java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<ImageView>> waiting=thumbnailTargets.get(key);
                        if(waiting!=null)for(java.lang.ref.WeakReference<ImageView> reference:waiting){
                            ImageView imageView=reference.get();
                            if(imageView!=null&&key.equals(imageView.getTag()))imageView.setImageBitmap(result);
                        }
                    }else if(result==null){
                        android.util.Log.w("GaleriaPropia","Miniatura no disponible para "+uri+" (video="+videoResult+")");
                    }
                    thumbnailTargets.remove(key);pendingThumbs.remove(key);
                });
            });
        }catch(RejectedExecutionException saturated){thumbnailTargets.remove(key);pendingThumbs.remove(key);}
    }
    private void openFolder(Folder folder){
        RecyclerView.LayoutManager currentManager=grid.getLayoutManager();
        if(currentManager instanceof GridLayoutManager){
            GridLayoutManager folderManager=(GridLayoutManager)currentManager;
            savedFolderScrollPosition=folderManager.findFirstVisibleItemPosition();
            View first=savedFolderScrollPosition>=0?folderManager.findViewByPosition(savedFolderScrollPosition):null;
            savedFolderScrollOffset=first==null?0:first.getTop()-grid.getPaddingTop();
        }
        history.clear();
        folderMode=false;
        ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(columns);
        albumMode=false;
        filter="";
        activeAlbumId=null;
        activeFolderId=folder.id;
        selected.clear();
        rebuildVisiblePhotos();
        updateHeader();
        adapter.notifyDataSetChanged();
    }
    private void restoreFolderListPosition(){
        grid.post(()->{
            RecyclerView.LayoutManager manager=grid.getLayoutManager();
            if(manager instanceof GridLayoutManager){
                ((GridLayoutManager)manager).scrollToPositionWithOffset(
                    Math.max(0,Math.min(savedFolderScrollPosition,Math.max(0,folders.size()-1))),
                    savedFolderScrollOffset
                );
            }
        });
    }
    private static class NavState{final boolean albumMode,folderMode;final String filter,albumId;NavState(boolean a,boolean fm,String f,String id){albumMode=a;folderMode=fm;filter=f;albumId=id;}}
    private static class Photo{final Uri uri;final String name,folder,bucketId,volumeName,path,folderId;final long date,size;final boolean video;Photo(Uri u,String n,long d,long s,String f,String b,String v,String p,String fi,boolean isVideo){uri=u;name=n;date=d;size=s;folder=f;bucketId=b;volumeName=v;path=p;folderId=fi;video=isVideo;}}
    private static class Album{final String id,name;final Uri cover;int count=0;Album(String i,String n,Uri u){id=i;name=n;cover=u;}}
    private static class Folder{final String id,fullPath,displayName;final Uri cover;final ArrayList<Uri> previews=new ArrayList<>();int count=0;Folder(String i,String p,String n,Uri u){id=i;fullPath=p;displayName=n;cover=u;}}
}