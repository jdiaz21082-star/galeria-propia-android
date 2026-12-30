package com.galeria.propia;

import android.app.Activity;
import androidx.core.content.FileProvider;
import java.io.File;
import android.content.ContentUris;
import android.database.Cursor;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.provider.MediaStore;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import androidx.exifinterface.media.ExifInterface;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ViewerActivity extends Activity {
    private final ArrayList<String> sequence=new ArrayList<>();
    private final ExecutorService imageLoader=Executors.newSingleThreadExecutor();
    private final ExecutorService sequenceLoader=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Matrix matrix=new Matrix();
    private ImageView image;
    private FrameLayout root;
    private TextView message;
    private int index=0,loadToken=0;
    private float fitScale=1f,lastX,lastY;
    private boolean dragging=false;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ArrayList<String> incoming=getIntent().getStringArrayListExtra("photo_sequence");
        if(incoming!=null)for(String item:incoming)if(item!=null&&!item.trim().isEmpty())sequence.add(item);
        String initial=getIntent().getDataString();
        if(sequence.isEmpty()&&initial!=null)sequence.add(initial);
        if(sequence.isEmpty()){finish();return;}
        index=Math.max(0,Math.min(sequence.size()-1,getIntent().getIntExtra("photo_index",0)));
        root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        image=new ImageView(this);image.setBackgroundColor(Color.BLACK);image.setScaleType(ImageView.ScaleType.MATRIX);
        root.addView(image,new FrameLayout.LayoutParams(-1,-1));
        message=new TextView(this);message.setTextColor(Color.WHITE);message.setTextSize(14);message.setGravity(Gravity.CENTER);
        message.setPadding(24,16,24,16);message.setText("Cargando fotografía original…");
        FrameLayout.LayoutParams msgLp=new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER);
        root.addView(message,msgLp);
        setContentView(root);

        scaleDetector=new ScaleGestureDetector(this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector detector){
                if(image.getDrawable()==null)return false;
                float current=matrixScale()/fitScale;
                float desired=Math.max(1f,Math.min(6f,current*detector.getScaleFactor()));
                float applied=desired/current;
                matrix.postScale(applied,applied,detector.getFocusX(),detector.getFocusY());
                constrainMatrix();image.setImageMatrix(matrix);return true;
            }
            @Override public boolean onScaleBegin(ScaleGestureDetector detector){dragging=false;return true;}
        });
        gestureDetector=new GestureDetector(this,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                if(image.getDrawable()==null)return true;
                if(matrixScale()/fitScale>1.05f)fitImage();
                else{matrix.postScale(2.5f,2.5f,e.getX(),e.getY());constrainMatrix();image.setImageMatrix(matrix);}
                return true;
            }
            @Override public boolean onFling(MotionEvent e1,MotionEvent e2,float velocityX,float velocityY){
                if(e1==null||e2==null||scaleDetector.isInProgress()||matrixScale()/fitScale>1.05f)return false;
                float dx=e2.getX()-e1.getX(),dy=e2.getY()-e1.getY();
                if(Math.abs(dx)>100&&Math.abs(dx)>Math.abs(dy)*1.25f){
                    showPhoto(index+(dx<0?1:-1));return true;
                }
                if(Math.abs(dy)>110&&Math.abs(dy)>Math.abs(dx)*1.2f){
                    if(dy<0)showActions();else showInformation();return true;
                }
                return false;
            }
        });
        image.setOnTouchListener((v,event)->{
            try{
                scaleDetector.onTouchEvent(event);
                gestureDetector.onTouchEvent(event);
                switch(event.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        lastX=event.getX();lastY=event.getY();dragging=false;break;
                    case MotionEvent.ACTION_MOVE:
                        if(event.getPointerCount()==1&&!scaleDetector.isInProgress()&&matrixScale()/fitScale>1.05f){
                            float dx=event.getX()-lastX,dy=event.getY()-lastY;
                            if(Math.abs(dx)+Math.abs(dy)>1f){matrix.postTranslate(dx,dy);constrainMatrix();image.setImageMatrix(matrix);dragging=true;}
                        }
                        lastX=event.getX();lastY=event.getY();break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        dragging=false;break;
                }
            }catch(Exception ex){showGestureError();}
            return true;
        });
        showPhoto(index);
        if(getIntent().getBooleanExtra("viewer_query_media",false))loadCompleteSequence();
    }

    private void loadCompleteSequence(){
        final String requestedVolume=getIntent().getStringExtra("viewer_volume");
        final String bucket=getIntent().getStringExtra("viewer_bucket");
        final String relativePath=getIntent().getStringExtra("viewer_relative_path");
        final String sort=getIntent().getStringExtra("viewer_sort");
        final boolean ascending=getIntent().getBooleanExtra("viewer_ascending",false);
        try{
            sequenceLoader.execute(()->{
                ArrayList<String> complete=new ArrayList<>();
                java.util.LinkedHashSet<String> volumes=new java.util.LinkedHashSet<>();
                if(requestedVolume!=null&&!requestedVolume.isEmpty())volumes.add(requestedVolume);
                else if(Build.VERSION.SDK_INT>=29){
                    try{volumes.addAll(MediaStore.getExternalVolumeNames(this));}catch(Exception ignored){}
                }else volumes.add("external");
                for(String volume:volumes){
                    try{
                        Uri collection=Build.VERSION.SDK_INT>=29?MediaStore.Images.Media.getContentUri(volume):MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                        String selection=bucket!=null&&!bucket.isEmpty()
                            ?MediaStore.Images.ImageColumns.BUCKET_ID+"=?"
                            :(relativePath!=null&&!relativePath.isEmpty()?MediaStore.MediaColumns.RELATIVE_PATH+"=?":null);
                        String[] args=selection==null?null:new String[]{bucket!=null&&!bucket.isEmpty()?bucket:relativePath};
                        String order;
                        if("name".equals(sort))order=MediaStore.MediaColumns.DISPLAY_NAME+(ascending?" ASC":" DESC");
                        else if("size".equals(sort))order=MediaStore.MediaColumns.SIZE+(ascending?" ASC":" DESC");
                        else order=MediaStore.MediaColumns.DATE_ADDED+(ascending?" ASC":" DESC");
                        try(Cursor cursor=getContentResolver().query(collection,new String[]{MediaStore.MediaColumns._ID},selection,args,order)){
                            if(cursor!=null){int id=cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);while(cursor.moveToNext())complete.add(ContentUris.withAppendedId(collection,cursor.getLong(id)).toString());}
                        }
                    }catch(Exception ignored){}
                }
                if(!complete.isEmpty())main.post(()->{
                    if(isFinishing()||isDestroyed())return;
                    String current=sequence.isEmpty()?null:sequence.get(Math.max(0,Math.min(index,sequence.size()-1)));
                    int newIndex=current==null?-1:complete.indexOf(current);
                    if(newIndex>=0){sequence.clear();sequence.addAll(complete);index=newIndex;}
                });
            });
        }catch(Exception ignored){}
    }

    private float matrixScale(){
        float[] values=new float[9];matrix.getValues(values);return Math.abs(values[Matrix.MSCALE_X]);
    }

    private void fitImage(){
        if(image==null||image.getDrawable()==null)return;
        int vw=image.getWidth(),vh=image.getHeight();
        int bw=image.getDrawable().getIntrinsicWidth(),bh=image.getDrawable().getIntrinsicHeight();
        if(vw<=0||vh<=0||bw<=0||bh<=0)return;
        fitScale=Math.min((float)vw/bw,(float)vh/bh);
        float left=(vw-bw*fitScale)/2f,top=(vh-bh*fitScale)/2f;
        matrix.reset();matrix.setScale(fitScale,fitScale);matrix.postTranslate(left,top);
        image.setImageMatrix(matrix);
    }

    private void constrainMatrix(){
        if(image==null||image.getDrawable()==null)return;
        int vw=image.getWidth(),vh=image.getHeight();
        if(vw<=0||vh<=0)return;
        RectF rect=new RectF(0,0,image.getDrawable().getIntrinsicWidth(),image.getDrawable().getIntrinsicHeight());
        matrix.mapRect(rect);
        float dx=0,dy=0;
        if(rect.width()<=vw)dx=(vw-rect.width())/2f-rect.left;
        else if(rect.left>0)dx=-rect.left;else if(rect.right<vw)dx=vw-rect.right;
        if(rect.height()<=vh)dy=(vh-rect.height())/2f-rect.top;
        else if(rect.top>0)dy=-rect.top;else if(rect.bottom<vh)dy=vh-rect.bottom;
        matrix.postTranslate(dx,dy);
    }

    private Bitmap decodeOriginal(Uri uri) throws Exception {
        // Android's ImageDecoder handles modern formats (HEIF/HEIC, AVIF and
        // camera RAW where supported) that BitmapFactory may fail to decode.
        if(Build.VERSION.SDK_INT>=28){
            try{
                ImageDecoder.Source source=ImageDecoder.createSource(getContentResolver(),uri);
                return ImageDecoder.decodeBitmap(source,(decoder,info,sourceInfo)->{
                    int width=info.getSize().getWidth(),height=info.getSize().getHeight();
                    ActivityManager manager=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
                    long memoryClass=manager==null?256L:manager.getMemoryClass();
                    long maxPixels=Math.min(48_000_000L,Math.max(24_000_000L,memoryClass*1024L*1024L/10L));
                    int sample=1;
                    while(((long)width/sample)*((long)height/sample)>maxPixels
                            ||Math.max(width,height)/sample>10000)sample*=2;
                    decoder.setTargetSampleSize(sample);
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
            }catch(OutOfMemoryError e){throw e;}
            catch(Exception modernDecoderFailure){
                // Preserve compatibility with formats handled by the legacy decoder.
                return decodeWithBitmapFactory(uri);
            }
        }
        return decodeWithBitmapFactory(uri);
    }

    private Bitmap decodeWithBitmapFactory(Uri uri) throws Exception {
        int orientation=ExifInterface.ORIENTATION_NORMAL;
        try(InputStream exifStream=getContentResolver().openInputStream(uri)){
            if(exifStream!=null)orientation=new ExifInterface(exifStream).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
        }catch(Exception ignored){}
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
        try(InputStream in=getContentResolver().openInputStream(uri)){
            if(in==null)throw new IllegalStateException("Archivo no disponible");
            BitmapFactory.decodeStream(in,null,bounds);
        }
        if(bounds.outWidth<=0||bounds.outHeight<=0)throw new IllegalStateException("Formato de imagen no compatible o archivo dañado");
        ActivityManager manager=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
        long memoryClass=manager==null?256L:manager.getMemoryClass();
        long maxPixels=Math.min(48_000_000L,Math.max(24_000_000L,memoryClass*1024L*1024L/10L));
        int sample=1;
        while(((long)bounds.outWidth/sample)*((long)bounds.outHeight/sample)>maxPixels||Math.max(bounds.outWidth,bounds.outHeight)/sample>10000)sample*=2;
        BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=sample;options.inPreferredConfig=Bitmap.Config.ARGB_8888;
        Bitmap bitmap;
        try(InputStream in=getContentResolver().openInputStream(uri)){
            if(in==null)throw new IllegalStateException("Archivo no disponible");
            bitmap=BitmapFactory.decodeStream(in,null,options);
        }
        if(bitmap==null)throw new IllegalStateException("Android no pudo decodificar la imagen original");
        Matrix orient=new Matrix();
        switch(orientation){
            case ExifInterface.ORIENTATION_ROTATE_90:orient.setRotate(90);break;
            case ExifInterface.ORIENTATION_ROTATE_180:orient.setRotate(180);break;
            case ExifInterface.ORIENTATION_ROTATE_270:orient.setRotate(270);break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:orient.setScale(-1,1);break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:orient.setScale(1,-1);break;
            case ExifInterface.ORIENTATION_TRANSPOSE:orient.setRotate(90);orient.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_TRANSVERSE:orient.setRotate(270);orient.postScale(-1,1);break;
            default:break;
        }
        if(orientation!=ExifInterface.ORIENTATION_NORMAL&&orientation!=ExifInterface.ORIENTATION_UNDEFINED){
            Bitmap corrected=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),orient,true);
            if(corrected!=bitmap){bitmap.recycle();bitmap=corrected;}
        }
        return bitmap;
    }

    private void showPhoto(int next){
        if(next<0||next>=sequence.size()){
            Toast.makeText(this,next<0?"Primera fotografía":"Última fotografía",Toast.LENGTH_SHORT).show();return;
        }
        index=next;
        final boolean hasPreviousImage=image.getDrawable()!=null;
        // Keep the previous frame visible while decoding the next photo.
        // This avoids a blank flash and prevents the new bitmap from being
        // drawn once at the identity matrix before the fit matrix is applied.
        if(!hasPreviousImage){message.setVisibility(View.VISIBLE);message.setText("Cargando fotografía original…");}
        else message.setVisibility(View.GONE);
        final int token=++loadToken;final Uri uri;
        try{uri=Uri.parse(sequence.get(index));}
        catch(Exception e){message.setText("No se reconoce la dirección de esta fotografía.");return;}
        try{
            imageLoader.execute(()->{
                Bitmap bitmap=null;String error=null;
                try{bitmap=decodeOriginal(uri);}
                catch(OutOfMemoryError e){error="Memoria insuficiente para abrir esta fotografía. Intenta reducir el zoom o cerrar otras aplicaciones.";}
                catch(Exception e){error=e.getClass().getSimpleName()+": "+(e.getMessage()==null?"No se pudo leer el archivo.":e.getMessage());}
                final Bitmap result=bitmap;final String failure=error;
                main.post(()->{
                    if(isFinishing()||token!=loadToken){if(result!=null&&!result.isRecycled())result.recycle();return;}
                    if(result!=null){
                        image.setImageBitmap(result);
                        if(image.getWidth()>0&&image.getHeight()>0){
                            fitImage();
                        }else{
                            image.setVisibility(View.INVISIBLE);
                            image.post(()->{if(token==loadToken&&!isFinishing()){fitImage();image.setVisibility(View.VISIBLE);}});
                        }
                        message.setVisibility(View.GONE);
                    }else{
                        if(image.getDrawable()==null)message.setVisibility(View.VISIBLE);
                        message.setText("No se pudo abrir la fotografía original.\n"+(failure==null?"":failure));
                    }
                });
            });
        }catch(Exception e){message.setText("No se pudo iniciar la carga de la fotografía.");}
    }

    private void showActions(){
        PopupMenu menu=new PopupMenu(this,root);
        menu.getMenu().add("Compartir fotografía").setOnMenuItemClickListener(item->{sharePhoto();return true;});
        menu.getMenu().add("Información de fotografía").setOnMenuItemClickListener(item->{showInformation();return true;});
        menu.getMenu().add("Cerrar visor").setOnMenuItemClickListener(item->{finish();return true;});
        menu.show();
    }

    private void sharePhoto(){
        if(sequence.isEmpty())return;
        try{
            Uri uri=Uri.parse(sequence.get(index));
            if("file".equals(uri.getScheme()))uri=FileProvider.getUriForFile(this,getPackageName()+".files",new File(uri.getPath()));
            Intent send=new Intent(Intent.ACTION_SEND);send.setType("image/*");
            send.putExtra(Intent.EXTRA_STREAM,uri);send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send,"Compartir fotografía"));
        }catch(Exception e){Toast.makeText(this,"No se pudo compartir la fotografía.",Toast.LENGTH_SHORT).show();}
    }

    private void showInformation(){
        if(sequence.isEmpty()||isFinishing())return;
        Uri uri=Uri.parse(sequence.get(index));String name=uri.getLastPathSegment();long size=-1;
        try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(c!=null&&c.moveToFirst()){
                int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=c.getColumnIndex(OpenableColumns.SIZE);
                if(n>=0)name=c.getString(n);if(s>=0&&!c.isNull(s))size=c.getLong(s);
            }
        }catch(Exception ignored){}
        String details="Archivo: "+(name==null?"Desconocido":name);
        if(size>=0)details+="\nTamaño: "+android.text.format.Formatter.formatShortFileSize(this,size);
        details+="\nFotografía "+(index+1)+" de "+sequence.size();
        new AlertDialog.Builder(this).setTitle("Información").setMessage(details).setPositiveButton("Cerrar",null).show();
    }

    private void showGestureError(){
        Toast.makeText(this,"No se pudo completar ese gesto. La fotografía permanece abierta.",Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy(){
        loadToken++;imageLoader.shutdownNow();sequenceLoader.shutdownNow();super.onDestroy();
    }
}
